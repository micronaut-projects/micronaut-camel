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
package io.micronaut.camel.httpclient;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.FluentProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The exchange continues off the I/O thread of the HTTP client, with the propagated context of the caller.
 */
@MicronautTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MicronautHttpContinuationTest implements TestPropertyProvider {

    static final AtomicReference<String> THREAD = new AtomicReference<>();
    static final AtomicReference<Marker> MARKER = new AtomicReference<>();

    final RecordingServer service = RecordingServer.start();

    @Inject
    FluentProducerTemplate producer;

    @Inject
    HttpClientRegistry<HttpClient> clientRegistry;

    @Inject
    CamelContext camelContext;

    @Override
    public Map<String, String> getProperties() {
        return Map.of(
            "spec.name", "MicronautHttpContinuationTest",
            "micronaut.http.services.inventory.url", service.url());
    }

    @AfterAll
    void stop() {
        service.close();
    }

    @Test
    void theRouteContinuesOffTheEventLoopWithThePropagatedContext() {
        Marker marker = new Marker("caller");
        String reply;
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(marker).propagate()) {
            reply = producer.to("direct:continuation").request(String.class);
        }

        assertEquals("ok", reply);
        assertNotNull(THREAD.get());
        assertFalse(THREAD.get().toLowerCase(Locale.ROOT).contains("eventloop"), "continued on " + THREAD.get());
        assertEquals(marker, MARKER.get());
    }

    @Test
    void anExchangeThatTheExecutorRejectsFailsRatherThanContinuingOnTheEventLoop() throws Exception {
        MicronautHttpComponent rejecting = new MicronautHttpComponent(clientRegistry, () -> command -> {
            throw new RejectedExecutionException("Saturated");
        });
        camelContext.addComponent("rejecting-http", rejecting);
        AtomicReference<String> continued = new AtomicReference<>();
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from("direct:rejected")
                    .to("rejecting-http:inventory/stock")
                    .process(exchange -> continued.set(Thread.currentThread().getName()));
            }
        });

        Exchange exchange = producer.to("direct:rejected").send();

        assertInstanceOf(RejectedExecutionException.class, exchange.getException());
        assertNull(continued.get(), "the route continued on " + continued.get());
    }

    record Marker(String name) implements PropagatedContextElement {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautHttpContinuationTest")
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            from("direct:continuation")
                .to("micronaut-http:inventory/stock")
                .process(exchange -> {
                    THREAD.set(Thread.currentThread().getName());
                    MARKER.set(PropagatedContext.getOrEmpty().find(Marker.class).orElse(null));
                });
        }
    }
}
