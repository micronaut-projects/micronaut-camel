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
package io.micronaut.camel.redis;

import io.lettuce.core.RedisURI;
import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConfiguration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisNode;
import org.springframework.data.redis.connection.RedisSentinelConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Spring Data Redis beans of the Micronaut Redis configuration. Creating them does not connect to Redis.
 */
class SpringRedisFactoryTest {

    @Test
    void aStandaloneServer() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("redis.uri", "redis://localhost:6390/3"))) {
            LettuceConnectionFactory factory = context.getBean(LettuceConnectionFactory.class);

            assertEquals("localhost", factory.getStandaloneConfiguration().getHostName());
            assertEquals(6390, factory.getStandaloneConfiguration().getPort());
            assertEquals(3, factory.getDatabase());
            assertTrue(context.containsBean(RedisTemplate.class));
        }
    }

    @Test
    void aRedisSentinelMaster() {
        // micronaut-redis 7.2 cannot create its own RedisClient from a redis-sentinel URI, so the configuration of the
        // server is checked on its own
        RedisConfiguration server = SpringRedisFactory.serverConfiguration(
            RedisURI.create("redis-sentinel://localhost:26379,localhost:26380/2#mymaster"));

        RedisSentinelConfiguration sentinel = assertInstanceOf(RedisSentinelConfiguration.class, server);
        assertEquals("mymaster", sentinel.getMaster().getName());
        assertEquals(Set.of("localhost:26379", "localhost:26380"),
            sentinel.getSentinels().stream().map(RedisNode::asString).collect(Collectors.toSet()));
        assertEquals(2, sentinel.getDatabase());
    }

    @Test
    void aUriWithoutServerIsRejected() {
        RedisURI uri = new RedisURI();

        assertThrows(IllegalStateException.class, () -> SpringRedisFactory.serverConfiguration(uri));
    }

    @Test
    void aUnixDomainSocket() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("redis.uri", "redis-socket:///tmp/redis.sock?database=4"))) {
            LettuceConnectionFactory factory = context.getBean(LettuceConnectionFactory.class);

            assertNotNull(factory.getSocketConfiguration());
            assertEquals("/tmp/redis.sock", factory.getSocketConfiguration().getSocket());
            assertEquals(4, factory.getDatabase());
        }
    }

    @Test
    void notWithARedisCluster() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("redis.uris", "redis://localhost:7000,redis://localhost:7001"))) {
            assertFalse(context.containsBean(RedisConnectionFactory.class));
            assertFalse(context.containsBean(RedisTemplate.class));
        }
    }

    @Test
    void canBeDisabled() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "redis.uri", "redis://localhost:6390",
            "micronaut.camel.redis.enabled", "false"))) {
            assertFalse(context.containsBean(RedisConnectionFactory.class));
            assertNull(context.findBean(RedisTemplate.class).orElse(null));
        }
    }
}
