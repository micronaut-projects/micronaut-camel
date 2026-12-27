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
import org.apache.camel.Message;
import org.apache.camel.support.DefaultHeaderFilterStrategy;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hop-by-hop headers are not forwarded in either direction, and the credentials of the caller are not sent
 * unless the endpoint asks for it.
 */
@MicronautTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MicronautHttpHeadersTest implements TestPropertyProvider {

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
    void hopByHopAndCredentialHeadersAreNotSent() {
        producer.to("micronaut-http:inventory/stock")
            .withHeader("Authorization", "Bearer caller-token")
            .withHeader("Cookie", "SESSION=caller")
            .withHeader("Proxy-Authorization", "Basic cHJveHk6cHJveHk=")
            .withHeader("Keep-Alive", "timeout=5")
            .withHeader("Connection", "X-Hop")
            .withHeader("X-Hop", "1")
            .withHeader("X-Kept", "yes")
            .send();

        RecordingServer.Request request = service.last();
        assertTrue(request.hasHeader("X-Kept"));
        assertFalse(request.hasHeader("Authorization"));
        assertFalse(request.hasHeader("Cookie"));
        assertFalse(request.hasHeader("Proxy-Authorization"));
        assertFalse(request.hasHeader("Keep-Alive"));
        assertFalse(request.hasHeader("X-Hop"), "a header named by Connection");
    }

    @Test
    void credentialsAreSentWhenTheEndpointForwardsThem() {
        producer.to("micronaut-http:inventory/stock?forwardCredentialHeaders=true")
            .withHeader("Authorization", "Bearer token")
            .withHeader("Cookie", "SESSION=abc")
            .withHeader("Proxy-Authorization", "Basic cHJveHk6cHJveHk=")
            .send();

        RecordingServer.Request request = service.last();
        assertEquals("Bearer token", request.headers().get("Authorization").get(0));
        assertEquals("SESSION=abc", request.headers().get("Cookie").get(0));
        assertFalse(request.hasHeader("Proxy-Authorization"), "hop-by-hop");
    }

    @Test
    void theContentTypeOfTheResponseReplacesTheOneOfTheRequest() {
        Exchange exchange = producer.to("micronaut-http:inventory/stock")
            .withHeader(Exchange.CONTENT_TYPE, "application/json")
            .withBody("{}")
            .send();

        assertEquals("text/plain", exchange.getMessage().getHeader(Exchange.CONTENT_TYPE));
    }

    @Test
    void aContentTypeThatTheFilterRejectsIsNotAMessageHeader() {
        DefaultHeaderFilterStrategy strategy = new DefaultHeaderFilterStrategy();
        strategy.setLowerCase(true);
        strategy.getInFilter().add("content-type");
        camelContext.getRegistry().bind("noContentType", strategy);

        Exchange exchange = producer.to("micronaut-http:inventory/stock?headerFilterStrategy=#noContentType")
            .withHeader(Exchange.CONTENT_TYPE, "application/json")
            .withBody("{}")
            .send();

        assertNull(exchange.getException());
        assertEquals("ok", exchange.getMessage().getBody(String.class));
        assertNull(exchange.getMessage().getHeader(Exchange.CONTENT_TYPE));
    }

    @Test
    void hopByHopResponseHeadersAreNotMessageHeaders() {
        service.respond(200, Map.of("Content-Type", "text/plain", "Connection", "X-Secret-Hop", "X-Secret-Hop", "1",
            "Proxy-Authenticate", "Basic realm=proxy", "X-Visible", "yes"), "ok");

        Exchange exchange = producer.to("micronaut-http:inventory/stock").send();

        Message message = exchange.getMessage();
        assertEquals("yes", message.getHeader("X-Visible"));
        assertNull(message.getHeader("X-Secret-Hop"), "a header named by Connection");
        assertNull(message.getHeader("Proxy-Authenticate"));
        assertNull(message.getHeader("Connection"));
    }
}
