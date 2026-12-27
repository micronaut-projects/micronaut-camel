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
import com.rabbitmq.client.DefaultConsumer;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.RecoverableChannel;
import com.rabbitmq.client.ShutdownSignalException;
import io.micronaut.rabbitmq.connect.ChannelPool;
import io.micronaut.rabbitmq.connect.recovery.TemporarilyDownException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A subscription to a queue, on a channel and a thread of its own, so that its messages are processed one
 * at a time.
 *
 * <p>It subscribes again, on another channel, when it loses its channel: with the connection, when the
 * broker closes the channel, or when the broker cancels the subscription as the queue is deleted. It
 * tries until it succeeds or is ended, at the recovery interval of the connection. That also declares the
 * queue again, with {@code autoDeclare}. Nothing is recovered when the automatic or the topology recovery
 * of the connection is disabled.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class RabbitmqSubscription {

    private static final Logger LOG = LoggerFactory.getLogger(RabbitmqSubscription.class);
    /**
     * How many messages that need no acknowledgement wait for the thread of a subscription, as many as the
     * RabbitMQ client keeps for a channel. The prefetch count limits those that need one.
     */
    private static final int MAX_UNACKNOWLEDGED = 1000;

    private final MicronautRabbitmqConsumer consumer;
    private final MicronautRabbitmqEndpoint endpoint;
    private final String queue;
    private final ChannelPool channels;
    private final ExecutorService recoveryExecutor;
    private final boolean acknowledged;
    private final Lock lock = new ReentrantLock();
    private volatile boolean ended;
    private @Nullable Listener listener;

    /**
     * @param consumer         Processes the messages
     * @param queue            The queue
     * @param channels         The channels of the connection
     * @param recoveryExecutor Runs the recovery of the subscription
     */
    RabbitmqSubscription(MicronautRabbitmqConsumer consumer, String queue, ChannelPool channels, ExecutorService recoveryExecutor) {
        this.consumer = consumer;
        this.endpoint = consumer.getEndpoint();
        this.queue = queue;
        this.channels = channels;
        this.recoveryExecutor = recoveryExecutor;
        this.acknowledged = endpoint.getAcknowledgeMode() != AcknowledgeMode.NONE;
    }

    /**
     * Subscribes to the queue, now or, when the broker is down, once the connection is up.
     *
     * @throws IOException if the broker refuses the subscription, for example as there is no such queue
     */
    void start() throws IOException {
        try {
            subscribe(channels.getChannel());
        } catch (IOException | ShutdownSignalException e) {
            if (!isConnectionDown(e) || !channels.isTopologyRecoveryEnabled()) {
                throw e;
            }
            LOG.warn("The RabbitMQ connection '{}' is down. The queue '{}' is consumed once it is up.", channels.getName(), queue);
            recover();
        }
    }

    /**
     * Ends the subscription. The channel is closed once the message that is being processed is settled.
     */
    void end() {
        Listener current;
        lock.lock();
        try {
            ended = true;
            current = listener;
            listener = null;
        } finally {
            lock.unlock();
        }
        if (current != null) {
            current.cancel();
        }
    }

    private void subscribe(Channel channel) throws IOException {
        lock.lock();
        try {
            if (ended) {
                channels.returnChannel(channel);
                return;
            }
            Listener next = new Listener(channel);
            try {
                next.start();
                endpoint.declare(channel, List.of(queue));
                channel.basicQos(endpoint.getPrefetchCount());
                channel.basicConsume(queue, !acknowledged, next.tag, false, endpoint.isExclusive(), endpoint.consumerArguments(), next);
            } catch (IOException | RuntimeException e) {
                next.release();
                throw e;
            }
            listener = next;
        } finally {
            lock.unlock();
        }
    }

    private void recover() {
        lock.lock();
        try {
            if (!ended) {
                listener = null;
                recoveryExecutor.execute(this::subscribeAgain);
            }
        } finally {
            lock.unlock();
        }
    }

    private void subscribeAgain() {
        int attempt = 0;
        while (!ended) {
            try {
                subscribe(channels.getChannelWithRecoveringDelay(attempt++));
                if (!ended) {
                    LOG.info("Consuming the queue '{}' again", queue);
                }
                return;
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException | RuntimeException e) {
                if (isConnectionDown(e)) {
                    LOG.debug("The RabbitMQ connection '{}' is still down", channels.getName());
                } else {
                    LOG.warn("Cannot consume the queue '{}' again, trying later: {}", queue, reason(e));
                }
            }
        }
    }

    private static boolean isConnectionDown(Exception e) {
        return e instanceof TemporarilyDownException
            || e instanceof ShutdownSignalException signal && signal.isHardError()
            || e.getCause() instanceof ShutdownSignalException cause && cause.isHardError();
    }

    /**
     * @return The reason, which the RabbitMQ client has in the signal that is the cause of its exception
     */
    private static @Nullable String reason(Exception e) {
        return e.getCause() instanceof ShutdownSignalException cause ? cause.getMessage() : e.getMessage();
    }

    /**
     * Receives the messages of the subscription, and then what ends it, and handles them one after the
     * other on a thread of its own: the threads that the RabbitMQ client calls it on also receive the
     * replies to the requests of the connection, which a route may wait for.
     */
    private final class Listener extends DefaultConsumer {

        private final String tag = "camel-" + UUID.randomUUID();
        private final AtomicBoolean released = new AtomicBoolean();
        /** The messages, whose number the prefetch count limits if they are acknowledged, and then what ends the subscription. */
        private final BlockingQueue<Runnable> events = acknowledged ? new LinkedBlockingQueue<>() : new LinkedBlockingQueue<>(MAX_UNACKNOWLEDGED);
        private final ExecutorService executor;

        Listener(Channel channel) {
            super(channel);
            // a pool with a single thread would run what exceeds its queue on the thread of the client, and
            // Camel has none that keeps the order with virtual threads
            this.executor = endpoint.getCamelContext().getExecutorServiceManager()
                .newCachedThreadPool(consumer, "MicronautRabbitmqConsumer[" + queue + "]");
        }

        /**
         * Starts to handle what the client reports.
         */
        void start() {
            executor.execute(this::handleEvents);
        }

        private void handleEvents() {
            try {
                Runnable event = events.take();
                while (event != null) {
                    handle(event);
                    event = released.get() ? events.poll() : events.take();
                }
            } catch (InterruptedException _) {
                // the Camel context has stopped
                Thread.currentThread().interrupt();
                release();
            }
        }

        private void handle(Runnable event) {
            try {
                event.run();
            } catch (RuntimeException e) {
                LOG.error("Error consuming the queue '{}'", queue, e);
            }
        }

        /**
         * Hands something over to the thread of the subscription. It runs on a thread of the RabbitMQ client,
         * which only waits when messages without acknowledgement are received faster than they are processed.
         */
        private void add(Runnable event) {
            try {
                boolean added = false;
                while (!added && !released.get()) {
                    added = events.offer(event, 1, TimeUnit.SECONDS);
                }
            } catch (InterruptedException _) {
                // the connection is closing
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void handleDelivery(String consumerTag, Envelope envelope, BasicProperties properties, byte[] body) {
            add(() -> process(envelope, properties, body));
        }

        private void process(Envelope envelope, BasicProperties properties, byte[] body) {
            // the client still has messages that the broker sent before the subscription or its channel ended:
            // the broker delivers them again, except those that it takes for acknowledged
            if (acknowledged && (ended || !getChannel().isOpen())) {
                return;
            }
            consumer.onMessage(getChannel(), envelope, properties, body);
        }

        @Override
        public void handleCancelOk(String consumerTag) {
            add(this::release);
        }

        @Override
        public void handleCancel(String consumerTag) {
            add(() -> lost("The broker cancelled the subscription to the queue '{}'", queue));
        }

        @Override
        public void handleShutdownSignal(String consumerTag, ShutdownSignalException signal) {
            add(() -> {
                if (ended || signal.isInitiatedByApplication()) {
                    release();
                } else {
                    lost("The channel of the subscription to the queue '{}' was closed: {}", queue, signal.getMessage());
                }
            });
        }

        void cancel() {
            try {
                getChannel().basicCancel(tag);
                if (!getChannel().isOpen()) {
                    // closed meanwhile, so the end of the subscription may not be reported
                    release();
                }
            } catch (IOException | ShutdownSignalException e) {
                LOG.debug("The subscription to the queue '{}' has ended already: {}", queue, e.getMessage());
                release();
            }
        }

        void release() {
            if (released.compareAndSet(false, true)) {
                RabbitmqChannels.close(getChannel(), channels);
                // still handles what is left, and wakes up if there is nothing
                if (!events.offer(() -> { })) {
                    LOG.trace("The subscription to the queue '{}' has deliveries left, which wake it up", queue);
                }
                endpoint.getCamelContext().getExecutorServiceManager().shutdown(executor);
            }
        }

        private void lost(String message, @Nullable Object... arguments) {
            boolean recoverable = getChannel() instanceof RecoverableChannel && channels.isTopologyRecoveryEnabled();
            release();
            if (ended) {
                return;
            }
            LOG.warn(message, arguments);
            if (recoverable) {
                recover();
            } else {
                LOG.error("The queue '{}' is no longer consumed: the recovery of the RabbitMQ connection '{}' is disabled",
                    queue, channels.getName());
            }
        }
    }
}
