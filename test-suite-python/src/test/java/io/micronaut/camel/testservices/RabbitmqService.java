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
import org.testcontainers.rabbitmq.RabbitMQContainer;

import java.util.Map;

/**
 * Starts a RabbitMQ broker for the tests that select the {@code docs-rabbitmq} environment, and configures
 * Micronaut RabbitMQ with it, as {@code TestPropertyProvider} does in the Java, Kotlin and Groovy suites:
 * Micronaut Test calls a {@code TestPropertyProvider} before the application context, and with it the GraalPy
 * runtime, exists, so a Python test class cannot provide the properties of the services it starts.
 */
@ContextConfigurer
public final class RabbitmqService implements ApplicationContextConfigurer {

    private static @Nullable RabbitMQContainer rabbit;

    @Override
    public void configure(ApplicationContext applicationContext) {
        // the environments of @MicronautTest are only known once the context is built
        Environment environment = applicationContext.getEnvironment();
        if (environment.getActiveNames().contains("docs-rabbitmq")) {
            RabbitMQContainer broker = start();
            environment.addPropertySource(PropertySource.of("docs-rabbitmq", Map.of(
                "rabbitmq.host", broker.getHost(),
                "rabbitmq.port", broker.getAmqpPort(),
                "rabbitmq.username", broker.getAdminUsername(),
                "rabbitmq.password", broker.getAdminPassword())));
        }
    }

    /**
     * Stops the broker.
     */
    public static synchronized void stop() {
        if (rabbit != null) {
            rabbit.stop();
            rabbit = null;
        }
    }

    private static synchronized RabbitMQContainer start() {
        if (rabbit == null) {
            RabbitMQContainer container = new RabbitMQContainer("rabbitmq:3.13-management");
            container.start();
            rabbit = container;
        }
        return rabbit;
    }
}
