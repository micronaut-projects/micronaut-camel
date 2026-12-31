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

import io.lettuce.core.api.StatefulConnection;
import org.apache.camel.Exchange;
import org.apache.camel.support.DefaultProducer;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;

/**
 * Runs the command of its endpoint. The producers of a server share a connection, except for the commands
 * that wait for a value, as they would keep the others waiting.
 *
 * <p>The thread of the route waits for the reply, so that the route does not continue on a thread of the
 * Redis client, where another command could never get its reply. Stopping the producer closes the connections
 * that wait for a value, which fails their exchanges: they may otherwise wait forever.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class MicronautRedisProducer extends DefaultProducer {

    /** The connections of the commands that wait for a value. */
    private final Set<StatefulConnection<byte[], byte[]>> waiting = ConcurrentHashMap.newKeySet();

    MicronautRedisProducer(MicronautRedisEndpoint endpoint) {
        super(endpoint);
    }

    @Override
    public MicronautRedisEndpoint getEndpoint() {
        return (MicronautRedisEndpoint) super.getEndpoint();
    }

    @Override
    protected void doStop() throws Exception {
        waiting.forEach(StatefulConnection::close);
        super.doStop();
    }

    @Override
    public void process(Exchange exchange) {
        RedisServer server = getEndpoint().redisServer();
        Object result;
        if (getEndpoint().getCommand().isBlocking()) {
            try (StatefulConnection<byte[], byte[]> connection = server.connect()) {
                waiting.add(connection);
                try {
                    result = executeBlocking(exchange, connection);
                } finally {
                    waiting.remove(connection);
                }
            }
        } else {
            result = execute(exchange, server.shared());
        }
        if (result != RedisRequest.NO_RESULT) {
            exchange.getMessage().setBody(result);
        }
    }

    private @Nullable Object executeBlocking(Exchange exchange, StatefulConnection<byte[], byte[]> connection) {
        if (isStoppingOrStopped()) {
            // stopped while it connected, too late to close the connection
            throw new RejectedExecutionException("The producer is stopped: " + getEndpoint());
        }
        // the reply takes as long as the command waits for a value, and zero is without a limit
        Long wait = exchange.getIn().getHeader(MicronautRedisHeaders.TIMEOUT, Long.class);
        if (wait != null) {
            connection.setTimeout(wait <= 0 ? Duration.ZERO : connection.getTimeout().plusSeconds(wait));
        }
        return execute(exchange, connection);
    }

    private @Nullable Object execute(Exchange exchange, StatefulConnection<byte[], byte[]> connection) {
        return getEndpoint().getCommand().execute(
            new RedisRequest(getEndpoint(), exchange, RedisServer.commands(connection), connection.getTimeout()));
    }
}
