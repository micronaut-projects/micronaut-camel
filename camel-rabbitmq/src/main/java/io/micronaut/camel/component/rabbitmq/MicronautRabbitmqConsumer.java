/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.camel.component.rabbitmq;

import com.rabbitmq.client.AMQP.BasicProperties;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.ShutdownSignalException;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePattern;
import org.apache.camel.Processor;
import org.apache.camel.Suspendable;
import org.apache.camel.support.DefaultConsumer;
import org.apache.camel.trait.message.MessageTrait;
import org.apache.camel.trait.message.RedeliveryTraitPayload;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Consumes the messages of the queues of its endpoint, with {@code concurrentConsumers} subscriptions to
 * each queue, each on a thread of its own. The consumer executor of the Micronaut RabbitMQ connection only
 * hands the messages over, so a route that waits for the reply to a request on the same connection does not
 * keep the reply from being received.
 *
 * <p>A message is acknowledged once the route has processed it, after its reply is sent if it asks for
 * one, and rejected when the route fails or marks the exchange for rollback.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class MicronautRabbitmqConsumer extends DefaultConsumer implements Suspendable {

    private final List<RabbitmqSubscription> subscriptions = new ArrayList<>();
    private @Nullable RabbitmqBroker broker;
    private @Nullable ExecutorService recoveryExecutor;

    MicronautRabbitmqConsumer(MicronautRabbitmqEndpoint endpoint, Processor processor) {
        super(endpoint, processor);
    }

    @Override
    public MicronautRabbitmqEndpoint getEndpoint() {
        return (MicronautRabbitmqEndpoint) super.getEndpoint();
    }

    @Override
    protected void doStart() throws Exception {
        super.doStart();
        broker = getEndpoint().broker();
        recoveryExecutor = getEndpoint().getCamelContext().getExecutorServiceManager().newCachedThreadPool(this, "MicronautRabbitmqRecovery");
        subscribe();
    }

    @Override
    protected void doStop() throws Exception {
        unsubscribe();
        if (recoveryExecutor != null) {
            getEndpoint().getCamelContext().getExecutorServiceManager().shutdownNow(recoveryExecutor);
            recoveryExecutor = null;
        }
        super.doStop();
    }

    @Override
    protected void doSuspend() throws Exception {
        unsubscribe();
        super.doSuspend();
    }

    @Override
    protected void doResume() throws Exception {
        super.doResume();
        subscribe();
    }

    private void subscribe() throws IOException {
        RabbitmqBroker current = broker;
        ExecutorService executor = recoveryExecutor;
        if (current == null || executor == null) {
            throw new IllegalStateException("The consumer is not started: " + getEndpoint());
        }
        try {
            for (String queue : getEndpoint().queueNames()) {
                for (int i = 0; i < getEndpoint().getConcurrentConsumers(); i++) {
                    RabbitmqSubscription subscription = new RabbitmqSubscription(this, queue, current.channels(), executor);
                    subscriptions.add(subscription);
                    subscription.start();
                }
            }
        } catch (IOException | RuntimeException e) {
            unsubscribe();
            throw e;
        }
    }

    /**
     * Ends the subscriptions without waiting for the messages that the route is processing, which Camel
     * waits for: they are still acknowledged.
     */
    private void unsubscribe() {
        subscriptions.forEach(RabbitmqSubscription::end);
        subscriptions.clear();
    }

    /**
     * Processes a message, and acknowledges or rejects it.
     *
     * @param channel    The channel of the message
     * @param envelope   The envelope of the message
     * @param properties The properties of the message
     * @param body       The body of the message
     */
    @SuppressWarnings("java:S1181") // an error of the route must reject the message too, or the broker waits for it forever
    void onMessage(Channel channel, Envelope envelope, BasicProperties properties, byte[] body) {
        Exchange exchange = createExchange(false);
        try {
            boolean replyExpected = properties.getReplyTo() != null && !getEndpoint().isDisableReplyTo();
            if (replyExpected) {
                exchange.setPattern(ExchangePattern.InOut);
            }
            boolean processed = false;
            try {
                RabbitmqMessages.read(exchange.getIn(), envelope, properties, body, getEndpoint().getHeaderFilterStrategy());
                exchange.getIn().setPayloadForTrait(MessageTrait.REDELIVERY,
                    envelope.isRedeliver() ? RedeliveryTraitPayload.IS_REDELIVERY : RedeliveryTraitPayload.NON_REDELIVERY);
                getProcessor().process(exchange);
                processed = !exchange.isFailed() && !exchange.isRollbackOnly() && !exchange.isRollbackOnlyLast();
                if (processed && replyExpected) {
                    channel.basicPublish("", properties.getReplyTo(),
                        RabbitmqMessages.reply(exchange.getMessage(), properties, getEndpoint().getHeaderFilterStrategy()),
                        RabbitmqMessages.body(exchange.getMessage()));
                }
            } catch (Throwable e) {
                processed = false;
                exchange.setException(e);
            }
            if (exchange.getException() != null) {
                getExceptionHandler().handleException("Error processing a message of the exchange '" + envelope.getExchange()
                    + "' with routing key '" + envelope.getRoutingKey() + "'", exchange, exchange.getException());
            }
            settle(channel, envelope.getDeliveryTag(), processed, exchange);
        } finally {
            releaseExchange(exchange, false);
        }
    }

    private void settle(Channel channel, long deliveryTag, boolean processed, Exchange exchange) {
        if (getEndpoint().getAcknowledgeMode() == AcknowledgeMode.NONE) {
            return;
        }
        try {
            if (processed) {
                channel.basicAck(deliveryTag, false);
            } else {
                channel.basicNack(deliveryTag, false, getEndpoint().isRequeue());
            }
        } catch (IOException | ShutdownSignalException e) {
            getExceptionHandler().handleException("The channel was closed before the message was "
                + (processed ? "acknowledged" : "rejected") + ", so the broker delivers it again", exchange, e);
        }
    }
}
