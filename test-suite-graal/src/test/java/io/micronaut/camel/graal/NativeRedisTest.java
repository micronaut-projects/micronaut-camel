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
package io.micronaut.camel.graal;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The {@code micronaut-redis} component runs commands and consumes messages in a native image.
 */
@MicronautTest
@Property(name = "spec.name", value = "NativeRedisTest")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NativeRedisTest implements TestPropertyProvider {

    private static final RedisStub REDIS = new RedisStub();

    @Inject
    ProducerTemplate producer;

    @Inject
    Routes routes;

    @Override
    public Map<String, String> getProperties() {
        return Map.of("redis.uri", REDIS.uri());
    }

    @AfterAll
    void stopRedis() {
        REDIS.close();
    }

    @Test
    void commandsRunAndMessagesAreConsumed() throws InterruptedException {
        producer.sendBody("micronaut-redis:set?key=greeting", "Hello native");
        assertEquals("Hello native", producer.requestBody("micronaut-redis:get?key=greeting", ""));

        producer.sendBody("micronaut-redis:publish?channels=greetings", "Hello again");
        assertEquals("Hello again", routes.received.poll(10, TimeUnit.SECONDS));
    }

    @Singleton
    @Requires(property = "spec.name", value = "NativeRedisTest")
    static class Routes extends RouteBuilder {

        final BlockingQueue<String> received = new LinkedBlockingQueue<>();

        @Override
        public void configure() {
            from("micronaut-redis:subscribe?channels=greetings&concurrentConsumers=2")
                .process(exchange -> received.add(exchange.getIn().getBody(String.class)));
        }
    }
}
