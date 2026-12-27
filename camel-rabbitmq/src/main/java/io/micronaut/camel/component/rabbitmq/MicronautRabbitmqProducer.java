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
import com.rabbitmq.client.Delivery;
import com.rabbitmq.client.ShutdownSignalException;
import org.apache.camel.CamelExchangeException;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangeTimedOutException;
import org.apache.camel.Message;
import org.apache.camel.support.DefaultProducer;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Sends messages to a RabbitMQ exchange, each on a channel of its own from the pool of Micronaut RabbitMQ.
 *
 * <p>An exchange that expects no reply completes once the broker has confirmed the message, unless
 * {@code confirm} is {@code false}. One that expects a reply sends a request, whose reply is received
 * through the direct reply-to queue of RabbitMQ. It fails at once when the broker refuses it, unless
 * {@code confirm} is {@code false}.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class MicronautRabbitmqProducer extends DefaultProducer {

    private static final String DIRECT_REPLY_TO = "amq.rabbitmq.reply-to";
    private static final int PERSISTENT = 2;
    private static final int TRANSIENT = 1;

    private final Lock declaring = new ReentrantLock();
    private volatile boolean declared;
    private @Nullable RabbitmqBroker broker;

    MicronautRabbitmqProducer(MicronautRabbitmqEndpoint endpoint) {
        super(endpoint);
    }

    @Override
    public MicronautRabbitmqEndpoint getEndpoint() {
        return (MicronautRabbitmqEndpoint) super.getEndpoint();
    }

    @Override
    protected void doStart() throws Exception {
        super.doStart();
        broker = getEndpoint().broker();
    }

    @Override
    public void process(Exchange exchange) throws Exception {
        RabbitmqBroker current = broker;
        if (current == null) {
            throw new IllegalStateException("The producer is not started: " + getEndpoint());
        }
        Message message = exchange.getMessage();
        String exchangeName = message.getHeader(MicronautRabbitmqHeaders.EXCHANGE_OVERRIDE_NAME, getEndpoint().exchange(), String.class);
        String routingKey = message.getHeader(MicronautRabbitmqHeaders.ROUTING_OVERRIDE_KEY, getEndpoint().getRoutingKey(), String.class);
        if (exchangeName.isEmpty() && (routingKey == null || routingKey.isEmpty())) {
            throw new CamelExchangeException("The default exchange needs a routing key, the name of a queue", exchange);
        }
        Target target = new Target(exchangeName, routingKey != null ? routingKey : "");
        byte[] body = RabbitmqMessages.body(message);
        BasicProperties.Builder properties = RabbitmqMessages.properties(message, getEndpoint().getHeaderFilterStrategy());
        if (message.getHeader(MicronautRabbitmqHeaders.DELIVERY_MODE) == null) {
            properties.deliveryMode(getEndpoint().isPersistent() ? PERSISTENT : TRANSIENT);
        }

        Channel channel = current.channels().getChannel();
        Delivery reply = null;
        boolean completed = false;
        try {
            declare(channel);
            if (exchange.getPattern().isOutCapable()) {
                reply = request(channel, exchange, target, properties, body, current);
            } else if (getEndpoint().isConfirm()) {
                send(channel, exchange, target, properties.build(), body, current);
            } else {
                channel.basicPublish(target.exchange(), target.routingKey(), false, properties.build(), body);
            }
            completed = true;
        } finally {
            if (completed) {
                current.channels().returnChannel(channel);
            } else {
                // what was declared may be gone, and an answer of the broker may still arrive on the channel
                declared = false;
                RabbitmqChannels.closeWithoutWaiting(channel, current.channels());
            }
        }
        // for this endpoint only, and still there when the exchange is sent again after a failure
        message.removeHeader(MicronautRabbitmqHeaders.EXCHANGE_OVERRIDE_NAME);
        message.removeHeader(MicronautRabbitmqHeaders.ROUTING_OVERRIDE_KEY);
        if (reply != null) {
            RabbitmqMessages.read(message, reply.getEnvelope(), reply.getProperties(), reply.getBody(), getEndpoint().getHeaderFilterStrategy());
        }
    }

    /**
     * Declares the exchange and the queues before each message, as they may be gone: the broker confirms
     * a message that reaches no queue. Only the first time waits for the broker, to report what it refuses.
     */
    private void declare(Channel channel) throws IOException {
        if (!getEndpoint().isAutoDeclare()) {
            return;
        }
        if (declared) {
            getEndpoint().declareWithoutWaiting(channel, getEndpoint().queueNames());
            return;
        }
        declaring.lock();
        try {
            if (!declared) {
                getEndpoint().declare(channel, getEndpoint().queueNames());
                declared = true;
            }
        } finally {
            declaring.unlock();
        }
    }

    private void send(Channel channel, Exchange exchange, Target target, BasicProperties properties, byte[] body,
                      RabbitmqBroker current) throws Exception {
        try (RabbitmqPublication publication = new RabbitmqPublication(channel, confirmedSequenceNumber(channel), false)) {
            channel.basicPublish(target.exchange(), target.routingKey(), getEndpoint().isMandatory(), properties, body);
            publication.outcome().get(current.confirmTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            throw failure(exchange, target, e.getCause());
        } catch (TimeoutException _) {
            throw new CamelExchangeException("RabbitMQ did not confirm the message to " + target + " within "
                + current.confirmTimeout().toMillis() + " ms", exchange);
        }
    }

    /**
     * @return The sequence number of the next message, which the broker confirms
     */
    private static long confirmedSequenceNumber(Channel channel) throws IOException {
        if (channel.getNextPublishSeqNo() == 0) {
            channel.confirmSelect();
        }
        return channel.getNextPublishSeqNo();
    }

    /**
     * Sends a request, always as mandatory: a request that reaches no queue has no reply to wait for.
     */
    private Delivery request(Channel channel, Exchange exchange, Target target, BasicProperties.Builder properties, byte[] body,
                             RabbitmqBroker current) throws Exception {
        String correlationId = exchange.getMessage().getHeader(MicronautRabbitmqHeaders.CORRELATION_ID, String.class);
        String requestId = correlationId != null ? correlationId : UUID.randomUUID().toString();
        BasicProperties request = properties.correlationId(requestId).replyTo(DIRECT_REPLY_TO).build();
        long sequenceNumber = getEndpoint().isConfirm() ? confirmedSequenceNumber(channel) : 0;
        try (RabbitmqPublication publication = new RabbitmqPublication(channel, sequenceNumber, true)) {
            String consumerTag = channel.basicConsume(DIRECT_REPLY_TO, true, (_, delivery) -> {
                if (requestId.equals(delivery.getProperties().getCorrelationId())) {
                    publication.outcome().complete(delivery);
                }
            }, _ -> publication.outcome().completeExceptionally(new IOException("The broker cancelled the consumer of the reply")));
            channel.basicPublish(target.exchange(), target.routingKey(), true, request, body);
            Delivery reply = publication.outcome().get(current.replyTimeout().toMillis(), TimeUnit.MILLISECONDS);
            channel.basicCancel(consumerTag);
            return reply;
        } catch (ExecutionException e) {
            throw failure(exchange, target, e.getCause());
        } catch (TimeoutException _) {
            throw new ExchangeTimedOutException(exchange, current.replyTimeout().toMillis());
        }
    }

    private static CamelExchangeException failure(Exchange exchange, Target target, @Nullable Throwable cause) {
        String reason = cause instanceof ShutdownSignalException ? "the channel was closed" : String.valueOf(cause != null ? cause.getMessage() : null);
        return new CamelExchangeException("RabbitMQ did not accept the message to " + target + ": " + reason, exchange, cause);
    }

    /**
     * @param exchange   The exchange that a message is sent to
     * @param routingKey The routing key of the message
     */
    private record Target(String exchange, String routingKey) {

        @Override
        public String toString() {
            return (exchange.isEmpty() ? "the default exchange" : "exchange '" + exchange + "'") + " with routing key '" + routingKey + "'";
        }
    }
}
