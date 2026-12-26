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
import io.lettuce.core.cluster.RedisClusterClient;
import io.micronaut.camel.BeanProviders;
import io.micronaut.context.BeanProvider;
import io.micronaut.inject.qualifiers.Qualifiers;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.Endpoint;
import org.apache.camel.spi.PropertyConfigurer;
import org.apache.camel.support.DefaultComponent;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The {@code micronaut-redis} Camel component. It runs Redis commands, {@code micronaut-redis:set?key=greeting},
 * and consumes the messages of channels, {@code micronaut-redis:subscribe?channels=orders}, with the clients of
 * Micronaut Redis, {@code redis.*}, and without Spring.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Named(MicronautRedisComponent.SCHEME)
public class MicronautRedisComponent extends DefaultComponent {

    /**
     * The scheme of the component.
     */
    public static final String SCHEME = "micronaut-redis";

    private static final PropertyConfigurer ENDPOINT_CONFIGURER = new MicronautRedisEndpointConfigurer();
    private static final String DEFAULT_SERVER = "";

    private final BeanProvider<RedisClient> clients;
    private final BeanProvider<RedisClusterClient> clusterClients;
    private final Map<String, RedisServer> servers = new ConcurrentHashMap<>();

    /**
     * @param clients        The clients of single servers
     * @param clusterClients The clients of clusters
     */
    MicronautRedisComponent(BeanProvider<RedisClient> clients, BeanProvider<RedisClusterClient> clusterClients) {
        this.clients = clients;
        this.clusterClients = clusterClients;
    }

    /**
     * @return The configurer that binds the options of the endpoints without reflection, also in a native image
     */
    @Override
    public PropertyConfigurer getEndpointPropertyConfigurer() {
        return ENDPOINT_CONFIGURER;
    }

    @Override
    protected Endpoint createEndpoint(String uri, String remaining, Map<String, Object> parameters) throws Exception {
        MicronautRedisEndpoint endpoint = new MicronautRedisEndpoint(uri, this, RedisCommand.of(remaining));
        setProperties(endpoint, parameters);
        return endpoint;
    }

    @Override
    protected void doStop() throws Exception {
        servers.values().forEach(RedisServer::close);
        servers.clear();
        super.doStop();
    }

    /**
     * Finds a server or cluster of Micronaut Redis, without connecting to it.
     *
     * @param name The name of the server, or {@code null} for the one of {@code redis.uri} or {@code redis.uris}
     * @return The server
     */
    final RedisServer server(@Nullable String name) {
        return servers.computeIfAbsent(name == null ? DEFAULT_SERVER : name, key -> new RedisServer(client(name)));
    }

    private AbstractRedisClient client(@Nullable String name) {
        Optional<RedisClusterClient> cluster = BeanProviders.findSingle(clusterClients, name == null ? null : Qualifiers.byName(name));
        if (cluster.isPresent()) {
            return cluster.get();
        }
        return BeanProviders.findSingle(clients, name == null ? null : Qualifiers.byName(name))
            .orElseThrow(() -> new IllegalStateException(name == null
                ? "There is no Micronaut Redis client to use: configure redis.uri or redis.uris, or set the 'server' option to one of redis.servers.*"
                : "There is no Micronaut Redis server named '" + name + "': configure redis.servers." + name));
    }
}
