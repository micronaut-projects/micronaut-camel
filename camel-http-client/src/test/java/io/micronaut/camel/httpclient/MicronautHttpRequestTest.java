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

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.FluentProducerTemplate;
import org.apache.camel.http.base.HttpOperationFailedException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.List;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The method, body and headers of requests and responses.
 */
@MicronautTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MicronautHttpRequestTest implements TestPropertyProvider {

    final RecordingServer service = RecordingServer.start();

    @Inject
    FluentProducerTemplate producer;

    @Inject
    CamelContext camelContext;

    @Override
    public Map<String, String> getProperties() {
        return Map.of("micronaut.http.services.inventory.url", service.url());
    }

    @BeforeEach
    void reset() {
        service.reset();
    }

    @AfterAll
    void stop() {
        service.close();
    }

    @Test
    void theParametersAreAddedToTheQueryOption() {
        producer.to("micronaut-http:inventory/stock?query=item%3Dbook&warehouse=north").send();

        assertEquals("/stock?item=book&warehouse=north", service.last().uri());
    }

    @Test
    void anErrorBodyIsDecodedWithTheCharsetOfTheResponse() {
        service.respond(500, Map.of("Content-Type", "text/plain; charset=ISO-8859-1"), "Caf\u00e9 ferm\u00e9".getBytes(StandardCharsets.ISO_8859_1));

        Exchange exchange = producer.to("micronaut-http:inventory/stock").send();

        MicronautHttpOperationFailedException e = assertInstanceOf(MicronautHttpOperationFailedException.class, exchange.getException());
        assertEquals("Caf\u00e9 ferm\u00e9", e.getResponseBody());
    }

    @Test
    void theBodyOfAGetOrHeadRequestIsNotConverted() {
        for (String method : List.of("GET", "HEAD")) {
            Exchange exchange = producer.to("micronaut-http:inventory/stock")
                .withHeader(Exchange.HTTP_METHOD, method)
                .withBody(new Object())
                .send();

            assertNull(exchange.getException(), method);
            assertEquals(method, service.last().method());
            assertEquals("", service.last().body());
        }
    }

    @Test
    void extensionMethodsAreSentWithTheirName() {
        Exchange exchange = producer.to("micronaut-http:inventory/files?httpMethod=PROPFIND").send();

        assertNull(exchange.getException());
        assertEquals("PROPFIND", service.last().method());
    }

    @Test
    void aResponseWithoutContentTypeRemovesTheContentTypeOfTheRequest() {
        service.respond(204, Map.of(), "");

        Exchange exchange = producer.to("micronaut-http:inventory/stock")
            .withHeader(Exchange.CONTENT_TYPE, "text/plain")
            .withBody("5")
            .send();

        assertNull(exchange.getException());
        assertEquals("POST", service.last().method());
        assertEquals(204, exchange.getMessage().getHeader(Exchange.HTTP_RESPONSE_CODE));
        assertNull(exchange.getMessage().getHeader(Exchange.CONTENT_TYPE));
    }

    @Test
    void aUrlAfterTwoSlashesIsAUrl() {
        MicronautHttpEndpoint endpoint = camelContext.getEndpoint("micronaut-http://https://example.com/stock", MicronautHttpEndpoint.class);

        assertEquals("https://example.com", endpoint.getClientId());
        assertEquals("/stock", endpoint.getPath());
    }

    @Test
    void aUrlInThePathIsPartOfThePath() {
        MicronautHttpEndpoint endpoint = camelContext.getEndpoint("micronaut-http:inventory/proxy/https:example.com", MicronautHttpEndpoint.class);

        assertEquals("inventory", endpoint.getClientId());
        assertEquals("/proxy/https:example.com", endpoint.getPath());
    }

    @Test
    void aUrlNeedsAHost() {
        assertThrows(Exception.class, () -> camelContext.getEndpoint("micronaut-http:https:///stock"));
    }

    @Test
    void errorsAreHttpOperationFailedExceptions() {
        // the client follows redirects itself: a conflict with the location of the existing resource
        service.respond(409, Map.of("Location", "/elsewhere", "X-Reason", "moved"), "moved");

        Exchange exchange = producer.to("micronaut-http:inventory/stock").send();

        HttpOperationFailedException e = assertInstanceOf(HttpOperationFailedException.class, exchange.getException());
        assertEquals(409, e.getStatusCode());
        assertEquals("/elsewhere", e.getRedirectLocation());
        assertEquals("moved", e.getResponseHeaders().get("x-reason"));
        assertEquals(List.of("moved"),
            ((MicronautHttpOperationFailedException) e).getAllResponseHeaders().entrySet().stream()
                .filter(header -> header.getKey().equalsIgnoreCase("X-Reason"))
                .findFirst().orElseThrow().getValue());
    }
}
