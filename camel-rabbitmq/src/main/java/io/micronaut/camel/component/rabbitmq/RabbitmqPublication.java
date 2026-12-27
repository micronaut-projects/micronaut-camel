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
import com.rabbitmq.client.ConfirmListener;
import com.rabbitmq.client.Delivery;
import com.rabbitmq.client.ReturnListener;
import com.rabbitmq.client.ShutdownListener;
import com.rabbitmq.client.ShutdownSignalException;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/**
 * What becomes of the one message that is sent on a channel, until it is closed: the broker confirms it,
 * refuses it or returns it as it reaches no queue, or closes the channel, for example as the exchange
 * does not exist.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class RabbitmqPublication implements ConfirmListener, ReturnListener, ShutdownListener, AutoCloseable {

    private final Channel channel;
    private final long sequenceNumber;
    private final boolean replyExpected;
    private final CompletableFuture<@Nullable Delivery> outcome = new CompletableFuture<>();

    /**
     * @param channel        The channel
     * @param sequenceNumber The sequence number of the message, or zero if its confirmation is of no interest
     * @param replyExpected  Whether the message is a request, which is complete with its reply only
     */
    RabbitmqPublication(Channel channel, long sequenceNumber, boolean replyExpected) {
        this.channel = channel;
        this.sequenceNumber = sequenceNumber;
        this.replyExpected = replyExpected;
        channel.addConfirmListener(this);
        channel.addReturnListener(this);
        channel.addShutdownListener(this);
    }

    /**
     * @return Completes with the reply to the message, or with {@code null} once a message without a reply is confirmed
     */
    CompletableFuture<@Nullable Delivery> outcome() {
        return outcome;
    }

    @Override
    public void handleAck(long deliveryTag, boolean multiple) {
        if (!replyExpected && isConfirmed(deliveryTag, multiple)) {
            outcome.complete(null);
        }
    }

    @Override
    public void handleNack(long deliveryTag, boolean multiple) {
        if (isConfirmed(deliveryTag, multiple)) {
            outcome.completeExceptionally(new IOException("the broker refused it"));
        }
    }

    // the interface of the RabbitMQ client has these parameters
    @SuppressWarnings("java:S107")
    @Override
    public void handleReturn(int replyCode, String replyText, String exchange, String routingKey, BasicProperties properties, byte[] body) {
        // a returned message is confirmed too, after it is returned
        outcome.completeExceptionally(new IOException("it reaches no queue (" + replyCode + " " + replyText + ")"));
    }

    @Override
    public void shutdownCompleted(ShutdownSignalException cause) {
        outcome.completeExceptionally(cause);
    }

    @Override
    public void close() {
        channel.removeConfirmListener(this);
        channel.removeReturnListener(this);
        channel.removeShutdownListener(this);
    }

    private boolean isConfirmed(long deliveryTag, boolean multiple) {
        return sequenceNumber > 0 && (deliveryTag == sequenceNumber || multiple && deliveryTag > sequenceNumber);
    }
}
