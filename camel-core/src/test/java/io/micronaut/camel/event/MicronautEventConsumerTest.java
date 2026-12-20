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
package io.micronaut.camel.event;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ServiceStatus;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.apache.camel.spi.ExceptionHandler;
import org.apache.camel.spi.PooledObjectFactory;
import org.apache.camel.support.DefaultConsumer;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "MicronautEventConsumerTest")
@Property(name = "camel.main.exchange-factory", value = "pooled")
@Property(name = "camel.main.exchange-factory-statistics-enabled", value = "true")
class MicronautEventConsumerTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ApplicationEventPublisher<Object> publisher;

    @Test
    void aSuspendedRouteReceivesNoEventsUntilItIsResumed() throws Exception {
        MockEndpoint mock = camelContext.getEndpoint("mock:suspendable", MockEndpoint.class);
        mock.reset();
        mock.expectedBodiesReceived(new Suspendable("after"));

        camelContext.getRouteController().suspendRoute("suspendable");
        assertEquals(ServiceStatus.Suspended, camelContext.getRouteController().getRouteStatus("suspendable"));
        publisher.publishEvent(new Suspendable("while suspended"));

        camelContext.getRouteController().resumeRoute("suspendable");
        publisher.publishEvent(new Suspendable("after"));

        mock.assertIsSatisfied();
    }

    @Test
    void aSuspendedConsumerReceivesNoEvents() throws Exception {
        MockEndpoint mock = camelContext.getEndpoint("mock:suspendable", MockEndpoint.class);
        mock.reset();
        mock.expectedBodiesReceived(new Suspendable("resumed"));
        DefaultConsumer consumer = (DefaultConsumer) camelContext.getRoute("suspendable").getConsumer();

        consumer.suspend();
        publisher.publishEvent(new Suspendable("suspended"));
        consumer.resume();
        publisher.publishEvent(new Suspendable("resumed"));

        mock.assertIsSatisfied();
    }

    @Test
    void theExchangeIsReleasedWhenTheExceptionHandlerFails() {
        DefaultConsumer consumer = (DefaultConsumer) camelContext.getRoute("failing").getConsumer();
        consumer.setExceptionHandler(new FailingExceptionHandler());
        PooledObjectFactory.Statistics statistics = camelContext.getCamelContextExtension().getExchangeFactoryManager().getStatistics();
        long acquired = statistics.getCreatedCounter() + statistics.getAcquiredCounter();
        long released = statistics.getReleasedCounter();

        assertThrows(IllegalStateException.class, () -> publisher.publishEvent(new Failing()));

        statistics = camelContext.getCamelContextExtension().getExchangeFactoryManager().getStatistics();
        assertEquals(1, statistics.getCreatedCounter() + statistics.getAcquiredCounter() - acquired);
        assertEquals(1, statistics.getReleasedCounter() - released, "the exchange is released");
    }

    @Test
    void applicationEventsDoNotCreateTheComponentWhenNoRouteUsesIt() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "none"))) {
            context.publishEvent(new Suspendable("ignored"));

            assertTrue(context.getActiveBeanRegistrations(MicronautEventComponent.class).isEmpty(),
                "the micronaut-event component is not created");
        }
    }

    static final class FailingExceptionHandler implements ExceptionHandler {
        @Override
        public void handleException(Throwable exception) {
            handleException(null, null, exception);
        }

        @Override
        public void handleException(String message, Throwable exception) {
            handleException(message, null, exception);
        }

        @Override
        public void handleException(String message, Exchange exchange, Throwable exception) {
            throw new IllegalStateException("handler failed", exception);
        }
    }

    public record Suspendable(String name) {
    }

    public record Failing() {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautEventConsumerTest")
    static class Routes extends RouteBuilder {
        @Override
        public void configure() {
            from("micronaut-event:" + Suspendable.class.getName()).routeId("suspendable").to("mock:suspendable");

            from("micronaut-event:" + Failing.class.getName()).routeId("failing")
                .process(exchange -> {
                    throw new IllegalArgumentException("route failed");
                });
        }
    }
}
