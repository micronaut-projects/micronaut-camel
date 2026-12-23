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
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.AsyncHttpClient;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.AsyncProducer;
import org.apache.camel.CamelContext;
import org.apache.camel.Endpoint;
import org.apache.camel.Exchange;
import org.apache.camel.FluentProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.reactivestreams.Publisher;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        CountDownLatch sent = new CountDownLatch(1);
        MicronautHttpComponent rejecting = new MicronautHttpComponent(clientRegistry, () -> command -> {
            throw new RejectedExecutionException("Saturated");
        }) {
            @Override
            HttpClient client(String clientId) {
                return new PlainThreadClient(super.client(clientId), sent);
            }
        };
        camelContext.addComponent("rejecting-http", rejecting);
        AtomicReference<String> continued = new AtomicReference<>();
        AtomicReference<String> handlerThread = new AtomicReference<>();
        AtomicReference<Marker> handlerMarker = new AtomicReference<>();
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                onException(RejectedExecutionException.class)
                    .process(exchange -> {
                        handlerThread.set(Thread.currentThread().getName());
                        handlerMarker.set(PropagatedContext.getOrEmpty().find(Marker.class).orElse(null));
                    });

                from("direct:rejected")
                    .to("rejecting-http:inventory/stock")
                    .process(exchange -> continued.set(Thread.currentThread().getName()));
            }
        });

        Marker marker = new Marker("rejected caller");
        // an asynchronous call, which does not wait for the route: the error handler runs on the thread of the response,
        // to which this client, unlike the one of Micronaut, does not propagate the context
        Endpoint endpoint = camelContext.getEndpoint("direct:rejected");
        Exchange exchange = endpoint.createExchange();
        CountDownLatch done = new CountDownLatch(1);
        try (AsyncProducer asyncProducer = endpoint.createAsyncProducer()) {
            asyncProducer.start();
            try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(marker).propagate()) {
                asyncProducer.process(exchange, doneSync -> done.countDown());
            }
            sent.countDown();
            assertTrue(done.await(10, TimeUnit.SECONDS), "the exchange completes");
        }

        assertInstanceOf(RejectedExecutionException.class, exchange.getException());
        assertNull(continued.get(), "the route continued on " + continued.get());
        assertEquals("plain-response", handlerThread.get());
        assertEquals(marker, handlerMarker.get(), "the error handler has the context of the caller");
    }

    record Marker(String name) implements PropagatedContextElement {
    }

    /**
     * A client that receives the response on a thread without the context of the caller, once the request was sent.
     */
    record PlainThreadClient(HttpClient delegate, CountDownLatch sent) implements HttpClient {

        @Override
        public BlockingHttpClient toBlocking() {
            return delegate.toBlocking();
        }

        @Override
        public <I, O, E> Publisher<HttpResponse<O>> exchange(HttpRequest<I> request, Argument<O> bodyType, Argument<E> errorType) {
            return delegate.exchange(request, bodyType, errorType);
        }

        @Override
        public AsyncHttpClient toAsync() {
            return new AsyncHttpClient() {
                @Override
                public <I, O, E> CompletionStage<HttpResponse<O>> exchange(HttpRequest<I> request, Argument<O> bodyType, Argument<E> errorType) {
                    CompletableFuture<HttpResponse<O>> response = new CompletableFuture<>();
                    new Thread(() -> {
                        try {
                            sent.await();
                            response.complete(HttpResponse.ok());
                        } catch (InterruptedException e) {
                            response.completeExceptionally(e);
                        }
                    }, "plain-response").start();
                    return response;
                }

                @Override
                public boolean isRunning() {
                    return delegate.isRunning();
                }
            };
        }

        @Override
        public boolean isRunning() {
            return delegate.isRunning();
        }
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
