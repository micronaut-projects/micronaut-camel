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
package io.micronaut.camel.testservices;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.ApplicationContextConfigurer;
import io.micronaut.context.annotation.ContextConfigurer;
import io.micronaut.context.env.Environment;
import io.micronaut.context.env.PropertySource;
import org.jspecify.annotations.Nullable;
import org.testcontainers.containers.GenericContainer;

import java.util.Map;

/**
 * Starts a Redis server for the tests that select the {@code docs-redis} environment, whose configuration file
 * configures Micronaut Redis with it, as {@code TestPropertyProvider} does in the Java, Kotlin and Groovy suites: Micronaut Test calls
 * a {@code TestPropertyProvider} before the application context, and with it the GraalPy runtime, exists, so a
 * Python test class cannot provide the properties of the services it starts.
 */
@ContextConfigurer
public final class RedisService implements ApplicationContextConfigurer {

    private static @Nullable GenericContainer<?> redis;

    @Override
    public void configure(ApplicationContext applicationContext) {
        // the environments of @MicronautTest are only known once the context is built
        Environment environment = applicationContext.getEnvironment();
        if (environment.getActiveNames().contains("docs-redis")) {
            GenericContainer<?> server = start();
            environment.addPropertySource(PropertySource.of("docs-redis", Map.of(
                "docs.redis.uri", "redis://" + server.getHost() + ":" + server.getMappedPort(6379))));
        }
    }

    /**
     * Stops the server.
     */
    public static synchronized void stop() {
        if (redis != null) {
            redis.stop();
            redis = null;
        }
    }

    private static synchronized GenericContainer<?> start() {
        if (redis == null) {
            GenericContainer<?> container = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
            container.start();
            redis = container;
        }
        return redis;
    }
}
