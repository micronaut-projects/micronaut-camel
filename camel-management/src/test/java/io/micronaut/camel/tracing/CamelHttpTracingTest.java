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
package io.micronaut.camel.tracing;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.spi.CamelTracingService;
import org.apache.camel.telemetry.Tracer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "CamelHttpTracingTest")
@Property(name = "camel.opentelemetry2.enabled", value = "true")
class CamelHttpTracingTest {

    static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    static final String CALLER_SPAN_ID = "00f067aa0ba902b7";

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    CamelContext camelContext;

    @Inject
    InMemorySpanExporter exporter;

    @Test
    void platformHttpRequestsHaveASingleServerSpan() throws InterruptedException {
        assertEquals(CamelTracingMainListener.HTTP_SERVER_PATTERNS,
            ((Tracer) camelContext.hasService(CamelTracingService.class)).getExcludePatterns());

        client.toBlocking().retrieve(HttpRequest.GET("/orders")
            .header("traceparent", "00-" + TRACE_ID + "-" + CALLER_SPAN_ID + "-01"));

        awaitServerSpan();
        List<SpanData> spans = spans();
        List<SpanData> servers = spans.stream().filter(span -> span.getKind() == SpanKind.SERVER).toList();
        // Micronaut traces the request, Camel does not trace it again
        assertEquals(1, servers.size(), spans::toString);
        SpanData server = servers.get(0);
        assertEquals(CALLER_SPAN_ID, server.getParentSpanId());
        // the spans of the route belong to the request's trace, under Micronaut's server span
        List<SpanData> camelSpans = spans.stream().filter(span -> span != server).toList();
        assertFalse(camelSpans.isEmpty(), spans::toString);
        assertTrue(camelSpans.stream().anyMatch(span -> span.getParentSpanId().equals(server.getSpanId())), spans::toString);
    }

    private void awaitServerSpan() throws InterruptedException {
        // the server span ends after the response is written
        for (int i = 0; i < 100 && spans().stream().noneMatch(span -> span.getKind() == SpanKind.SERVER); i++) {
            Thread.sleep(50);
        }
    }

    private List<SpanData> spans() {
        return exporter.getFinishedSpanItems().stream().filter(span -> span.getTraceId().equals(TRACE_ID)).toList();
    }

    @Factory
    @Requires(property = "spec.name", value = "CamelHttpTracingTest")
    static class ExporterFactory {

        @Singleton
        InMemorySpanExporter exporter() {
            return InMemorySpanExporter.create();
        }

        @Singleton
        SpanProcessor spanProcessor(InMemorySpanExporter exporter) {
            return SimpleSpanProcessor.create(exporter);
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelHttpTracingTest")
    static class OrderRoutes extends RouteBuilder {

        @Override
        public void configure() {
            from("platform-http:/orders").routeId("orders").to("log:orders").setBody(constant("ok"));
        }
    }
}
