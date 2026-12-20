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
import org.apache.camel.Exchange;
import org.apache.camel.FluentProducerTemplate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The path and query of the message cannot send a request to another server than the one of the endpoint, nor
 * leave the path of the endpoint.
 */
@MicronautTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MicronautHttpSsrfTest implements TestPropertyProvider {

    final RecordingServer service = RecordingServer.start();
    final RecordingServer attacker = RecordingServer.start();

    @Inject
    FluentProducerTemplate producer;

    @Override
    public Map<String, String> getProperties() {
        return Map.of("micronaut.http.services.inventory.url", service.url());
    }

    @BeforeEach
    void reset() {
        service.reset();
        attacker.reset();
    }

    @AfterAll
    void stop() {
        service.close();
        attacker.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"//127.0.0.1:%d/latest/meta-data/", "///127.0.0.1:%d/latest/meta-data/", "/\\127.0.0.1:%d/latest/meta-data/"})
    void aSchemeRelativePathDoesNotChangeTheServerOfAService(String path) {
        Exchange exchange = producer.to("micronaut-http:inventory")
            .withHeader(Exchange.HTTP_PATH, path.formatted(attacker.port()))
            .send();

        assertNull(exchange.getException());
        assertTrue(attacker.requests().isEmpty(), "no request to the other server");
        assertEquals("/127.0.0.1:" + attacker.port() + "/latest/meta-data/", service.last().uri());
    }

    @Test
    void aSchemeRelativePathDoesNotChangeTheServerOfAUrl() {
        Exchange exchange = producer.to("micronaut-http:" + service.url())
            .withHeader(Exchange.HTTP_PATH, "//127.0.0.1:" + attacker.port() + "/admin")
            .send();

        assertNull(exchange.getException());
        assertTrue(attacker.requests().isEmpty(), "no request to the other server");
        assertEquals("/127.0.0.1:" + attacker.port() + "/admin", service.last().uri());
    }

    @Test
    void anAbsoluteUrlPathIsAPathOfTheService() {
        producer.to("micronaut-http:inventory")
            .withHeader(Exchange.HTTP_PATH, "http://127.0.0.1:" + attacker.port() + "/admin")
            .send();

        assertTrue(attacker.requests().isEmpty(), "no request to the other server");
        assertEquals("/http://127.0.0.1:" + attacker.port() + "/admin", service.last().uri());
    }

    @ParameterizedTest
    @ValueSource(strings = {"../admin", "/stock/../../admin", "%2e%2e/admin", ".%2E/admin", "./admin", "a/..", "..\\admin",
        // the dot segments that a service sees after decoding the path, or ignoring segment parameters
        "a%2F..%2F..%2Fadmin", "a%5C..%5Cadmin", "%252e%252e/admin", "..;x/admin", "%2e%2e%3Bx/admin", "%zz/admin"})
    void dotSegmentsAreRejected(String path) {
        Exchange exchange = producer.to("micronaut-http:inventory/api/stock")
            .withHeader(Exchange.HTTP_PATH, path)
            .send();

        assertInstanceOf(IllegalArgumentException.class, exchange.getException());
        assertTrue(service.requests().isEmpty(), "no request sent");
    }

    @Test
    void otherSegmentsWithDotsAreKept() {
        producer.to("micronaut-http:inventory/api").withHeader(Exchange.HTTP_PATH, "v1.2/...").send();

        assertEquals("/api/v1.2/...", service.last().uri());

        producer.to("micronaut-http:inventory/api").withHeader(Exchange.HTTP_PATH, "100%25").send();

        assertEquals("/api/100%25", service.last().uri());
    }

    @Test
    void theLeadingQuestionMarkOfTheQueryIsRemoved() {
        producer.to("micronaut-http:inventory/stock")
            .withHeader(Exchange.HTTP_QUERY, "?item=book")
            .send();

        assertEquals("/stock?item=book", service.last().uri());
    }
}
