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
import jakarta.jms.ConnectionFactory;
import org.apache.camel.CamelContext;
import org.apache.camel.component.amqp.AMQPComponent;
import org.apache.qpid.jms.JmsConnectionFactory;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * An AMQP component with a broker of its own, declared with {@code camel.beans.*} or created in code, is
 * not given the AMQP connection factory bean, whereas the {@code amqp} component is, as Camel cannot
 * autowire one among the connection factories.
 */
@MicronautTest
@Property(name = "spec.name", value = "AmqpOwnConnectionOptionsTest")
@Property(name = "camel.beans.other", value = "#class:org.apache.camel.component.amqp.AMQPComponent")
@Property(name = "camel.beans.other.host", value = "other-broker")
class AmqpOwnConnectionOptionsTest {

    @Inject
    CamelContext camelContext;

    @Inject
    @Named("first")
    JmsConnectionFactory bean;

    @Test
    void aComponentWithItsOwnBrokerKeepsIt() {
        assertSame(bean, camelContext.getComponent("amqp", AMQPComponent.class).getConfiguration().getConnectionFactory());

        // camel-main initializes a component of camel.beans before it sets the options, so the component does
        // not create a connection factory from its host, as without Micronaut, and it is not given the bean
        AMQPComponent other = camelContext.getComponent("other", AMQPComponent.class);
        assertEquals("other-broker", other.getHost());
        assertNull(other.getConfiguration().getConnectionFactory());
    }

    @Test
    void aComponentCreatedWithItsOwnBrokerKeepsIt() {
        AMQPComponent created = new AMQPComponent();
        created.setHost("created-broker");
        camelContext.addComponent("created", created);

        JmsConnectionFactory own = assertInstanceOf(JmsConnectionFactory.class,
            camelContext.getComponent("created", AMQPComponent.class).getConfiguration().getConnectionFactory());
        assertEquals("amqp://created-broker:5672", own.getRemoteURI());
    }

    @Factory
    @Requires(property = "spec.name", value = "AmqpOwnConnectionOptionsTest")
    static class ConnectionFactories {

        @Bean
        @Singleton
        @Named("first")
        JmsConnectionFactory first() {
            return new JmsConnectionFactory("amqp://first:5672");
        }

        // as the connection factories of Micronaut JMS, so that Camel cannot autowire one
        @Bean
        @Singleton
        @Named("jms")
        ConnectionFactory jms() {
            return (ConnectionFactory) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ConnectionFactory.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == arguments[0];
                    case "toString" -> "jms";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        }
    }
}
