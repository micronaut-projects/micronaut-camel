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
package io.micronaut.camel.rabbitmq;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.component.springrabbit.SpringRabbitMQComponent;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * An application's own primary Spring AMQP connection factory is used by Camel, and nothing of the
 * integration, such as an admin, connects to the broker of Micronaut RabbitMQ instead.
 */
@MicronautTest
@Property(name = "spec.name", value = "SpringRabbitCustomConnectionFactoryTest")
@Property(name = "rabbitmq.host", value = "micronaut-broker")
class SpringRabbitCustomConnectionFactoryTest {

    @Inject
    CamelContext camelContext;

    @Inject
    @Named("user")
    ConnectionFactory userConnectionFactory;

    @Test
    void camelUsesThePrimaryConnectionFactoryOfTheApplication() {
        SpringRabbitMQComponent component = camelContext.getComponent("spring-rabbitmq", SpringRabbitMQComponent.class);
        assertSame(userConnectionFactory, component.getConnectionFactory());
        // no admin of Micronaut's broker: Camel declares with the endpoint's connection factory
        assertNull(component.getAmqpAdmin());
    }

    @Factory
    @Requires(property = "spec.name", value = "SpringRabbitCustomConnectionFactoryTest")
    static class UserConnectionFactory {

        @Bean(preDestroy = "destroy")
        @Singleton
        @Primary
        @Named("user")
        CachingConnectionFactory userConnectionFactory() {
            return new CachingConnectionFactory("user-broker", 5673);
        }
    }
}
