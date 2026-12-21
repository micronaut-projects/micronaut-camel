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
package io.micronaut.camel.http;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.AsyncCallback;
import org.apache.camel.AsyncProcessor;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.support.AsyncProcessorSupport;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The exchanges and request bodies of the requests are released whatever happens to the request, and a
 * route that completes on a thread of its own does not write the response on that thread.
 */
@MicronautTest
@Property(name = "spec.name", value = "PlatformHttpLifecycleTest")
class PlatformHttpLifecycleTest {

    static final AtomicInteger STEPS_AFTER_TIMEOUT = new AtomicInteger();
    static final String ASYNC_THREAD = "route-own-thread";
    static final AtomicReference<TrackingStream> LATE_STREAM = new AtomicReference<>();

    @Inject
    @Client("/")
    HttpClient httpClient;

    @Inject
    CamelContext camelContext;

    @Inject
    MicronautPlatformHttpEngine engine;

    @Inject
    @Named(TaskExecutors.BLOCKING)
    Executor executor;

    @Test
    void timedOutRequestStopsTheRoute() throws Exception {
        STEPS_AFTER_TIMEOUT.set(0);

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> httpClient.toBlocking().retrieve("/slow"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatus());

        // the delay ends after the timeout: the next step does not run, and the exchange is done
        Thread.sleep(1000);
        awaitNoInflightExchange();
        assertEquals(0, STEPS_AFTER_TIMEOUT.get());
    }

    @Test
    void aResponseStreamTheRouteReturnsAfterTheTimeoutIsClosed() throws Exception {
        TrackingStream late = new TrackingStream();
        LATE_STREAM.set(late);

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> httpClient.toBlocking().retrieve("/late-stream"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatus());

        awaitNoInflightExchange();
        assertTrue(late.closed.get(), "the stream nobody writes is closed");
    }

    @Test
    void asynchronousCompletionWritesTheResponseOnTheExecutorWithTheRequestContext() {
        String written = httpClient.toBlocking().retrieve("/async");

        assertNotEquals(ASYNC_THREAD, written.substring(0, written.indexOf(' ')));
        assertTrue(written.endsWith(" /async"), written);
    }

    @Test
    void streamedBodyOfASuspendedRouteIsClosed() throws Exception {
        MicronautPlatformHttpConsumer consumer = consumer("/streamed");
        camelContext.getRouteController().suspendRoute("streamed");
        try {
            TrackingStream body = new TrackingStream();
            MutableHttpResponse<?> response = consumer.handle(HttpRequest.POST("/streamed", ""), "/streamed", Map.of(),
                body, executor, System.nanoTime()).get(5, TimeUnit.SECONDS);

            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.status());
            assertTrue(body.closed.get());
        } finally {
            camelContext.getRouteController().resumeRoute("streamed");
        }
    }

    @Test
    void streamedBodyOfATimedOutRequestIsClosed() throws Exception {
        TrackingStream body = new TrackingStream();
        long longAgo = System.nanoTime() - TimeUnit.MINUTES.toNanos(1);

        MutableHttpResponse<?> response = consumer("/streamed").handle(HttpRequest.POST("/streamed", ""), "/streamed",
            Map.of(), body, executor, longAgo).get(5, TimeUnit.SECONDS);

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.status());
        assertTrue(body.closed.get());
        assertEquals(0, camelContext.getInflightRepository().size());
    }

    @Test
    void streamedBodyIsClosedWhenTheRouteIsDone() throws Exception {
        TrackingStream body = new TrackingStream();

        MutableHttpResponse<?> response = consumer("/streamed").handle(HttpRequest.POST("/streamed", ""), "/streamed",
            Map.of(), body, executor, System.nanoTime()).get(5, TimeUnit.SECONDS);

        assertEquals(HttpStatus.OK, response.status());
        assertTrue(body.closed.get());
        awaitNoInflightExchange();
    }

    private MicronautPlatformHttpConsumer consumer(String path) {
        return engine.getConsumers().stream()
            .map(MicronautPlatformHttpConsumer.class::cast)
            .filter(c -> c.getHttpPath().toString().equals(path))
            .findFirst()
            .orElseThrow();
    }

    private void awaitNoInflightExchange() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (camelContext.getInflightRepository().size() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(0, camelContext.getInflightRepository().size());
    }

    static final class TrackingStream extends ByteArrayInputStream {

        final AtomicBoolean closed = new AtomicBoolean();

        TrackingStream() {
            super("body".getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void close() throws IOException {
            closed.set(true);
            super.close();
        }
    }

    /**
     * Completes on a thread of its own, as a component completing on an event loop does. The body records
     * the thread that reads it to write the response, and the request it sees then.
     */
    static final class OwnThreadProcessor extends AsyncProcessorSupport implements AsyncProcessor {

        @Override
        public boolean process(Exchange exchange, AsyncCallback callback) {
            Thread thread = new Thread(() -> {
                exchange.getMessage().setBody(new ByteArrayInputStream(new byte[0]) {
                    @Override
                    public byte[] readAllBytes() {
                        String request = ServerRequestContext.currentRequest().map(HttpRequest::getPath).orElse("none");
                        return (Thread.currentThread().getName() + " " + request).getBytes(StandardCharsets.UTF_8);
                    }
                });
                callback.done(false);
            }, ASYNC_THREAD);
            thread.start();
            return false;
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "PlatformHttpLifecycleTest")
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            from("platform-http:/slow?requestTimeout=200")
                .delay(600)
                .process(e -> STEPS_AFTER_TIMEOUT.incrementAndGet())
                .setBody(constant("too late"));

            // the step that opens the response stream ends after the timeout
            from("platform-http:/late-stream?useStreaming=true&requestTimeout=200")
                .process(e -> {
                    Thread.sleep(600);
                    e.getMessage().setBody(LATE_STREAM.get());
                });

            from("platform-http:/async")
                .process(new OwnThreadProcessor());

            from("platform-http:/streamed?useStreaming=true&requestTimeout=60000").routeId("streamed")
                .setBody(constant("ok"));
        }
    }
}
