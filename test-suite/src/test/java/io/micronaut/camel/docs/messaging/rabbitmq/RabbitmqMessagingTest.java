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
package io.micronaut.camel.docs.messaging.rabbitmq;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Property;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.apache.camel.ConsumerTemplate;
import org.apache.camel.ProducerTemplate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

@MicronautTest
@Testcontainers(disabledWithoutDocker = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Property(name = "spec.name", value = "RabbitmqMessagingTest")
class RabbitmqMessagingTest implements TestPropertyProvider {

    private final RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:3.13-management");

    @Inject
    ApplicationContext applicationContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    ConsumerTemplate consumerTemplate;

    @Override
    public @NonNull Map<String, String> getProperties() {
        rabbit.start();
        // what Micronaut RabbitMQ is configured with, here the broker of the test
        return Map.of(
            "rabbitmq.host", rabbit.getHost(),
            "rabbitmq.port", String.valueOf(rabbit.getAmqpPort()),
            "rabbitmq.username", rabbit.getAdminUsername(),
            "rabbitmq.password", rabbit.getAdminPassword()
        );
    }

    @AfterAll
    void stopRabbit() {
        if (applicationContext != null) {
            applicationContext.stop();
        }
        rabbit.stop();
    }

    @Test
    void routesUseTheConnectionOfMicronautRabbitmq() {
        producerTemplate.sendBody("direct:dispatch-order", "order-1");

        assertEquals("order-1", consumerTemplate.receiveBody("seda:shipping", 30_000, String.class));
    }
}
