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
package io.micronaut.camel.component.rabbitmq;

import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.ResolveEndpointFailedException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The options of the endpoints, which are resolved without a connection.
 */
@MicronautTest
@Property(name = "camel.component.micronaut-rabbitmq.connection", value = "orders")
class MicronautRabbitmqEndpointTest {

    @Inject
    CamelContext camelContext;

    @Test
    void optionsOfTheUriAreSet() {
        MicronautRabbitmqEndpoint endpoint = endpoint("orders?queues=a,b&routingKey=k&exchangeType=topic&autoDeclare=true&durable=false"
            + "&autoDelete=true&acknowledgeMode=none&requeue=true&exclusive=true&prefetchCount=5&concurrentConsumers=2&disableReplyTo=true"
            + "&confirm=false&confirmTimeout=2s&mandatory=true&persistent=false&replyTimeout=1m&connection=other&arg.queue.x-max-length=10");

        assertEquals("orders", endpoint.getExchangeName());
        assertEquals("a,b", endpoint.getQueues());
        assertEquals("k", endpoint.getRoutingKey());
        assertEquals("topic", endpoint.getExchangeType());
        assertTrue(endpoint.isAutoDeclare());
        assertFalse(endpoint.isDurable());
        assertTrue(endpoint.isAutoDelete());
        assertEquals(AcknowledgeMode.NONE, endpoint.getAcknowledgeMode());
        assertTrue(endpoint.isRequeue());
        assertTrue(endpoint.isExclusive());
        assertEquals(5, endpoint.getPrefetchCount());
        assertEquals(2, endpoint.getConcurrentConsumers());
        assertTrue(endpoint.isDisableReplyTo());
        assertFalse(endpoint.isConfirm());
        assertEquals(Duration.ofSeconds(2), endpoint.getConfirmTimeout());
        assertTrue(endpoint.isMandatory());
        assertFalse(endpoint.isPersistent());
        assertEquals(Duration.ofMinutes(1), endpoint.getReplyTimeout());
        assertEquals("other", endpoint.getConnection());
        assertEquals(Map.of("queue.x-max-length", "10"), endpoint.getArgs());
    }

    @Test
    void anEndpointInheritsTheOptionsOfTheComponent() {
        assertEquals("orders", endpoint("orders").getConnection());
        assertFalse(endpoint("orders").isAutoDeclare());
        assertTrue(endpoint("orders").isMultipleConsumersSupported());
    }

    @Test
    void consumerArgumentsAreTyped() {
        assertEquals(Map.of("x-priority", 5, "x-stream-offset", 9999999999L, "flag", true, "name", "5a", "x-dead-letter-routing-key", "5"),
            endpoint("orders?arg.consumer.x-priority=5&arg.consumer.x-stream-offset=9999999999&arg.consumer.flag=true"
                + "&arg.consumer.name=5a&arg.consumer.x-dead-letter-routing-key=5&arg.queue.x-expires=1").consumerArguments());
    }

    @Test
    void incompleteEndpointsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> endpoint("orders?confirm=false&mandatory=true").createProducer());
        assertThrows(IllegalArgumentException.class, () -> endpoint("orders").createConsumer(exchange -> { }));
        assertThrows(IllegalArgumentException.class, () -> endpoint("orders?queues=a&concurrentConsumers=0").createConsumer(exchange -> { }));
        assertThrows(IllegalArgumentException.class, () -> endpoint("orders?queues=a&exclusive=true&concurrentConsumers=2").createConsumer(exchange -> { }));
        assertDoesNotThrow(() -> endpoint("orders?queues=a,b&exclusive=true").createConsumer(exchange -> { }));
        // one consumer for each queue, or the broker refuses the second one of an exclusive queue
        assertEquals(List.of("a", "b"), endpoint("orders?queues=a, b,a&exclusive=true").queueNames());
        assertThrows(IllegalArgumentException.class, () -> endpoint("orders?queues=a&prefetchCount=0").createConsumer(exchange -> { }));
        assertDoesNotThrow(() -> endpoint("orders?queues=a&prefetchCount=0&acknowledgeMode=none").createConsumer(exchange -> { }));
        assertThrows(IllegalArgumentException.class, () -> endpoint("orders?queues=a&prefetchCount=-1&acknowledgeMode=none").createConsumer(exchange -> { }));
        for (String mode : List.of("auto", "none")) {
            assertDoesNotThrow(() -> endpoint("orders?queues=a&prefetchCount=65535&acknowledgeMode=" + mode).createConsumer(exchange -> { }));
            assertThrows(IllegalArgumentException.class, () -> endpoint("orders?queues=a&prefetchCount=65536&acknowledgeMode=" + mode).createConsumer(exchange -> { }));
        }
        assertThrows(ResolveEndpointFailedException.class, () -> endpoint("orders?unknown=1"));
        assertThrows(ResolveEndpointFailedException.class, () -> endpoint(""));
    }

    @Test
    void aMissingConnectionIsReported() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> endpoint("orders").broker());

        assertTrue(e.getMessage().contains("named 'orders'"), e.getMessage());
    }

    private MicronautRabbitmqEndpoint endpoint(String uri) {
        return camelContext.getEndpoint("micronaut-rabbitmq:" + uri, MicronautRabbitmqEndpoint.class);
    }
}
