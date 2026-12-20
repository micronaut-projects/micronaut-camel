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

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "MicronautEventConsumerTest")
@Property(name = "camel.main.exchange-factory", value = "pooled")
@Property(name = "camel.main.exchange-factory-statistics-enabled", value = "true")
class MicronautEventConsumerTest {

    static final AtomicReference<CountDownLatch> PAUSED = new AtomicReference<>(new CountDownLatch(0));
    static final AtomicReference<CountDownLatch> RESUME = new AtomicReference<>(new CountDownLatch(0));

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

        assertThrows(IllegalStateException.class, () -> publisher.publishEvent(new Failing("detail")));

        statistics = camelContext.getCamelContextExtension().getExchangeFactoryManager().getStatistics();
        assertEquals(1, statistics.getCreatedCounter() + statistics.getAcquiredCounter() - acquired);
        assertEquals(1, statistics.getReleasedCounter() - released, "the exchange is released");
    }

    @Test
    void aConsumerStoppedWhileAnEventIsDispatchedDoesNotReceiveIt() throws Exception {
        MockEndpoint mock = camelContext.getEndpoint("mock:stopped-later", MockEndpoint.class);
        mock.reset();
        mock.expectedMessageCount(0);
        RecordingExceptionHandler handler = new RecordingExceptionHandler();
        ((DefaultConsumer) camelContext.getRoute("stopped-later").getConsumer()).setExceptionHandler(handler);
        PAUSED.set(new CountDownLatch(1));
        RESUME.set(new CountDownLatch(1));

        // the dispatcher delivers to the consumers in the order their routes started
        CompletableFuture<Void> publishing = CompletableFuture.runAsync(() -> publisher.publishEvent(new Paused()));
        assertTrue(PAUSED.get().await(10, TimeUnit.SECONDS), "the earlier consumer received the event");
        camelContext.getRouteController().stopRoute("stopped-later");
        RESUME.get().countDown();
        publishing.get(10, TimeUnit.SECONDS);

        mock.assertIsSatisfied();
        assertTrue(handler.messages.isEmpty(), handler.messages::toString);
        camelContext.getRouteController().startRoute("stopped-later");
    }

    @Test
    void theErrorMessageNamesTheTypeOfTheEventButNotItsContent() {
        RecordingExceptionHandler handler = new RecordingExceptionHandler();
        ((DefaultConsumer) camelContext.getRoute("failing").getConsumer()).setExceptionHandler(handler);

        publisher.publishEvent(new Failing("s3cret"));

        assertEquals(List.of("Error processing an application event of type " + Failing.class.getName()), handler.messages);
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

    static final class RecordingExceptionHandler implements ExceptionHandler {
        final List<String> messages = new CopyOnWriteArrayList<>();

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
            messages.add(String.valueOf(message));
        }
    }

    public interface Pausable {
    }

    public record Paused() implements Pausable {
    }

    public record Suspendable(String name) {
    }

    public record Failing(String detail) {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautEventConsumerTest")
    static class Routes extends RouteBuilder {
        @Override
        public void configure() {
            // the route that pauses starts, and receives the events, before the one stopped while it is paused
            from("micronaut-event:" + Paused.class.getName()).routeId("pausing")
                .process(exchange -> {
                    PAUSED.get().countDown();
                    if (!RESUME.get().await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("not resumed");
                    }
                });
            from("micronaut-event:" + Pausable.class.getName()).routeId("stopped-later").to("mock:stopped-later");

            from("micronaut-event:" + Suspendable.class.getName()).routeId("suspendable").to("mock:suspendable");

            from("micronaut-event:" + Failing.class.getName()).routeId("failing")
                .process(exchange -> {
                    throw new IllegalArgumentException("route failed");
                });
        }
    }
}
