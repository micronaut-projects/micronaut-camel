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

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ShutdownSignalException;
import io.micronaut.rabbitmq.connect.ChannelPool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.concurrent.TimeoutException;

/**
 * Closes channels that are not to be used again.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class RabbitmqChannels {

    private static final Logger LOG = LoggerFactory.getLogger(RabbitmqChannels.class);

    private RabbitmqChannels() {
    }

    /**
     * Closes a channel, and gives it back to its pool, which counts its channels.
     *
     * <p>A channel that the broker has closed is closed too: the RabbitMQ client otherwise opens it again,
     * with its consumers, when it recovers the connection.</p>
     *
     * @param channel  The channel
     * @param channels The pool of the channel
     */
    static void close(Channel channel, ChannelPool channels) {
        try {
            channel.close();
        } catch (IOException | TimeoutException | ShutdownSignalException e) {
            LOG.debug("The channel {} was closed already: {}", channel, e.getMessage());
        } finally {
            channels.returnChannel(channel);
        }
    }

    /**
     * Closes a channel like {@link #close(Channel, ChannelPool)}, in the background when it is open: the
     * broker answers the request to close it, which takes long when it did not answer in time before.
     *
     * @param channel  The channel
     * @param channels The pool of the channel
     */
    static void closeWithoutWaiting(Channel channel, ChannelPool channels) {
        if (channel.isOpen()) {
            Thread.ofVirtual().name("micronaut-rabbitmq-close").start(() -> close(channel, channels));
        } else {
            close(channel, channels);
        }
    }
}
