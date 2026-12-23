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

import io.micronaut.camel.component.rabbitmq.AcknowledgeMode;
import io.micronaut.camel.component.rabbitmq.MicronautRabbitmqEndpoint;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.ServiceStatus;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code micronaut-rabbitmq} component without a broker: its options are set by reflection, and its
 * routes start with a connection that is down.
 */
@MicronautTest
@Property(name = "spec.name", value = "NativeRabbitmqTest")
@Property(name = "rabbitmq.port", value = "1")
@Property(name = "camel.component.micronaut-rabbitmq.auto-declare", value = "true")
class NativeRabbitmqTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Test
    void optionsAreSet() {
        MicronautRabbitmqEndpoint endpoint = camelContext.getEndpoint(
            "micronaut-rabbitmq:orders?acknowledgeMode=none&prefetchCount=5&replyTimeout=2s&arg.queue.x-max-length=10",
            MicronautRabbitmqEndpoint.class);

        assertTrue(endpoint.isAutoDeclare());
        assertEquals(AcknowledgeMode.NONE, endpoint.getAcknowledgeMode());
        assertEquals(5, endpoint.getPrefetchCount());
        assertEquals(Duration.ofSeconds(2), endpoint.getReplyTimeout());
    }

    @Test
    void routesStartWhileTheBrokerIsDown() {
        assertEquals(ServiceStatus.Started, camelContext.getRouteController().getRouteStatus("native-rabbitmq"));
        assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody("micronaut-rabbitmq:default?routingKey=native", "order-1"));
    }

    @Singleton
    @Requires(property = "spec.name", value = "NativeRabbitmqTest")
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            from("micronaut-rabbitmq:default?queues=native").routeId("native-rabbitmq").to("log:native");
        }
    }
}
