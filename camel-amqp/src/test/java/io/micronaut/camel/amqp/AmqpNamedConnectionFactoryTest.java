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
package io.micronaut.camel.amqp;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.component.amqp.AMQPComponent;
import org.apache.qpid.jms.JmsConnectionFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * With several AMQP connection factories, {@code micronaut.camel.jms.connection-factory} selects one.
 */
@MicronautTest
@Property(name = "spec.name", value = "AmqpNamedConnectionFactoryTest")
@Property(name = "micronaut.camel.jms.connection-factory", value = "second")
class AmqpNamedConnectionFactoryTest {

    @Inject
    CamelContext camelContext;

    @Inject
    @Named("second")
    JmsConnectionFactory expected;

    @Test
    void theAmqpComponentUsesTheSelectedConnectionFactory() {
        assertSame(expected, camelContext.getComponent("amqp", AMQPComponent.class).getConfiguration().getConnectionFactory());
    }

    @Factory
    @Requires(property = "spec.name", value = "AmqpNamedConnectionFactoryTest")
    static class ConnectionFactories {

        @Bean
        @Singleton
        @Named("first")
        JmsConnectionFactory first() {
            return new JmsConnectionFactory("amqp://first:5672");
        }

        @Bean
        @Singleton
        @Named("second")
        JmsConnectionFactory second() {
            return new JmsConnectionFactory("amqp://second:5672");
        }
    }
}
