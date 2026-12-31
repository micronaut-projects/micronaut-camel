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

import io.lettuce.core.AbstractRedisClient;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulConnection;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.cluster.RedisClusterClient;
import io.lettuce.core.cluster.api.StatefulRedisClusterConnection;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The connections of the component to a Redis server or cluster, from a client of Micronaut Redis. They
 * carry bytes, whatever the codec of the application is. Lettuce restores a connection that is lost.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class RedisServer implements AutoCloseable {

    private final AbstractRedisClient client;
    private final Lock lock = new ReentrantLock();
    private @Nullable StatefulConnection<byte[], byte[]> shared;

    /**
     * @param client The client, that of a cluster or of a single server
     */
    RedisServer(AbstractRedisClient client) {
        this.client = client;
    }

    /**
     * @return The connection that the producers share, which connects the first time, and again until it succeeds
     */
    StatefulConnection<byte[], byte[]> shared() {
        lock.lock();
        try {
            StatefulConnection<byte[], byte[]> connection = shared;
            if (connection == null) {
                connection = connect();
                shared = connection;
            }
            return connection;
        } finally {
            lock.unlock();
        }
    }

    /**
     * @return A new connection, which the caller closes
     */
    StatefulConnection<byte[], byte[]> connect() {
        return client instanceof RedisClusterClient cluster
            ? cluster.connect(ByteArrayCodec.INSTANCE)
            : ((RedisClient) client).connect(ByteArrayCodec.INSTANCE);
    }

    /**
     * @return A new connection that receives messages, which the caller closes
     */
    StatefulRedisPubSubConnection<byte[], byte[]> connectPubSub() {
        return client instanceof RedisClusterClient cluster
            ? cluster.connectPubSub(ByteArrayCodec.INSTANCE)
            : ((RedisClient) client).connectPubSub(ByteArrayCodec.INSTANCE);
    }

    /**
     * The asynchronous commands are classes, while the synchronous ones are JDK proxies of them.
     *
     * @param connection A connection of this server
     * @return Its commands
     */
    static RedisClusterAsyncCommands<byte[], byte[]> commands(StatefulConnection<byte[], byte[]> connection) {
        return connection instanceof StatefulRedisClusterConnection<byte[], byte[]> cluster
            ? cluster.async()
            : ((StatefulRedisConnection<byte[], byte[]>) connection).async();
    }

    @Override
    public void close() {
        lock.lock();
        try {
            if (shared != null) {
                shared.close();
                shared = null;
            }
        } finally {
            lock.unlock();
        }
    }
}
