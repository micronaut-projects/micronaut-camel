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
package io.micronaut.camel.docs.integrations;

import io.lettuce.core.api.StatefulRedisConnection;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.apache.camel.FluentProducerTemplate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs Redis with Testcontainers.
 */
@MicronautTest
@Testcontainers(disabledWithoutDocker = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrderCacheRoutesTest implements TestPropertyProvider {

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

    @Inject
    FluentProducerTemplate producer;

    @Inject
    StatefulRedisConnection<String, String> redis;

    @Override
    public Map<String, String> getProperties() {
        REDIS.start();
        return Map.of("redis.uri", "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
    }

    @AfterAll
    void stopRedis() {
        REDIS.stop();
    }

    @Test
    void ordersAreCachedAndCounted() throws InterruptedException {
        assertNull(producer.to("direct:cache-order").withHeader("orderId", 1).withBody("2 books").send().getException());

        assertEquals("2 books", producer.to("direct:find-order").withHeader("orderId", 1).request(String.class));
        assertEquals("2 books", redis.sync().get("order:1"));
        assertTrue(redis.sync().ttl("order:1") > 3500);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (redis.sync().get("orders:count") == null && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertEquals("1", redis.sync().get("orders:count"));
    }
}
