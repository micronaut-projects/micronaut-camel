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
package io.micronaut.camel.component.redis;

import io.lettuce.core.LettuceFutures;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.ShutdownRunningTask;
import org.apache.camel.Suspendable;
import org.apache.camel.spi.ShutdownAware;
import org.apache.camel.support.DefaultConsumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Consumes the messages of the channels of its endpoint, on a connection of its own.
 *
 * <p>The Redis client delivers the messages on its own threads, which must not wait: the route runs on the
 * threads of the consumer, and the messages wait for them in a queue. Lettuce subscribes again when it
 * restores a connection that was lost. Redis does not keep the messages published in the meantime.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class MicronautRedisConsumer extends DefaultConsumer implements Suspendable, ShutdownAware {

    private static final Logger LOG = LoggerFactory.getLogger(MicronautRedisConsumer.class);

    private final BlockingQueue<ReceivedMessage> messages;
    /** How many threads process the messages of the queue. */
    private final AtomicInteger workers = new AtomicInteger();
    private final AtomicLong dropped = new AtomicLong();
    private @Nullable StatefulRedisPubSubConnection<byte[], byte[]> connection;
    private @Nullable ExecutorService executor;

    MicronautRedisConsumer(MicronautRedisEndpoint endpoint, Processor processor) {
        super(endpoint, processor);
        this.messages = new LinkedBlockingQueue<>(endpoint.getQueueSize());
    }

    @Override
    public MicronautRedisEndpoint getEndpoint() {
        return (MicronautRedisEndpoint) super.getEndpoint();
    }

    @Override
    protected void doStart() throws Exception {
        super.doStart();
        executor = getEndpoint().getCamelContext().getExecutorServiceManager()
            .newFixedThreadPool(this, "MicronautRedisConsumer", getEndpoint().getConcurrentConsumers());
        subscribe(executor);
    }

    @Override
    protected void doStop() throws Exception {
        unsubscribe();
        if (executor != null) {
            getEndpoint().getCamelContext().getExecutorServiceManager().shutdownGraceful(executor);
            executor = null;
        }
        messages.clear();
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
        if (executor != null) {
            subscribe(executor);
        }
    }

    @Override
    public boolean deferShutdown(ShutdownRunningTask shutdownRunningTask) {
        return false;
    }

    @Override
    public int getPendingExchangesSize() {
        return messages.size() + workers.get();
    }

    @Override
    public void prepareShutdown(boolean suspendOnly, boolean forced) {
        // the shutdown suspends the consumer, and waits for the pending messages
    }

    /**
     * @return How many messages were dropped because the queue was full
     */
    long droppedMessages() {
        return dropped.get();
    }

    private void subscribe(ExecutorService routeExecutor) {
        StatefulRedisPubSubConnection<byte[], byte[]> current = getEndpoint().redisServer().connectPubSub();
        connection = current;
        current.addListener(new RedisPubSubAdapter<>() {
            @Override
            public void message(byte[] channel, byte[] message) {
                receive(routeExecutor, new ReceivedMessage(null, channel, message));
            }

            @Override
            public void message(byte[] pattern, byte[] channel, byte[] message) {
                receive(routeExecutor, new ReceivedMessage(pattern, channel, message));
            }
        });
        byte[][] names = getEndpoint().channelNames().stream()
            .map(name -> name.getBytes(StandardCharsets.UTF_8))
            .toArray(byte[][]::new);
        try {
            RedisFuture<Void> subscription = getEndpoint().getCommand() == RedisCommand.PSUBSCRIBE
                ? current.async().psubscribe(names)
                : current.async().subscribe(names);
            LettuceFutures.awaitOrCancel(subscription, current.getTimeout().toNanos(), TimeUnit.NANOSECONDS);
        } catch (RuntimeException e) {
            unsubscribe();
            throw e;
        }
    }

    private void unsubscribe() {
        if (connection != null) {
            connection.close();
            connection = null;
        }
    }

    /**
     * Queues a message. It runs on a thread of the Redis client.
     */
    private void receive(ExecutorService routeExecutor, ReceivedMessage message) {
        if (messages.offer(message)) {
            if (startWorker()) {
                try {
                    routeExecutor.execute(this::processMessages);
                } catch (RejectedExecutionException e) {
                    workers.decrementAndGet();
                    LOG.debug("The consumer {} is stopped", getEndpoint(), e);
                }
            }
            return;
        }
        long count = dropped.incrementAndGet();
        // at 1, 2, 4, 8... messages, as a log entry for each would slow down the client even more
        if (Long.bitCount(count) == 1) {
            LOG.warn("The consumer {} receives messages faster than its route processes them, and has dropped {} so far:"
                + " see its queueSize and concurrentConsumers options", getEndpoint(), count);
        }
    }

    /**
     * Counts one more worker, unless there are {@code concurrentConsumers} already. The executor cannot limit
     * them, as it starts a thread for each task when Camel uses virtual threads.
     *
     * @return Whether to start a worker
     */
    private boolean startWorker() {
        int limit = getEndpoint().getConcurrentConsumers();
        return workers.getAndUpdate(count -> Math.min(count + 1, limit)) < limit;
    }

    private void processMessages() {
        do {
            try {
                ReceivedMessage message = messages.poll();
                while (message != null) {
                    process(message);
                    message = messages.poll();
                }
            } finally {
                workers.decrementAndGet();
            }
            // a message that came after the last poll, but before this worker was gone, has started no other
        } while (!messages.isEmpty() && startWorker());
    }

    private void process(ReceivedMessage message) {
        Exchange exchange = createExchange(false);
        try {
            exchange.getIn().setHeader(MicronautRedisHeaders.CHANNEL, new String(message.channel(), StandardCharsets.UTF_8));
            if (message.pattern() != null) {
                exchange.getIn().setHeader(MicronautRedisHeaders.PATTERN, new String(message.pattern(), StandardCharsets.UTF_8));
            }
            exchange.getIn().setBody(getEndpoint().read(message.body()));
            try {
                getProcessor().process(exchange);
            } catch (Exception e) {
                exchange.setException(e);
            }
            if (exchange.getException() != null) {
                getExceptionHandler().handleException("Error processing a Redis message", exchange, exchange.getException());
            }
        } finally {
            releaseExchange(exchange, false);
        }
    }

    /**
     * @param pattern The pattern that matched the channel, if any
     * @param channel The channel
     * @param body    The message
     */
    @SuppressWarnings("java:S6218") // it is never compared
    private record ReceivedMessage(byte @Nullable [] pattern, byte[] channel, byte[] body) {
    }
}
