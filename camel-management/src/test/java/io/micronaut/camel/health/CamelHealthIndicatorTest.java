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
package io.micronaut.camel.health;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.health.HealthCheck;
import org.apache.camel.health.HealthCheckHelper;
import org.apache.camel.health.HealthCheckRegistry;
import org.apache.camel.health.HealthCheckResultBuilder;
import org.apache.camel.impl.health.AbstractHealthCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "CamelHealthIndicatorTest")
@Property(name = "endpoints.health.details-visible", value = "ANONYMOUS")
@Property(name = "camel.health.exposure-level", value = "full")
class CamelHealthIndicatorTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    CamelContext camelContext;

    @Inject
    InventoryHealthCheck inventory;

    @Inject
    PaymentGatewayHealthCheck paymentGateway;

    @AfterEach
    void reset() {
        inventory.available = true;
        inventory.state = null;
        paymentGateway.failure = null;
    }

    @Test
    void camelChecksAreRegisteredByDefault() {
        HealthCheckRegistry registry = HealthCheckRegistry.get(camelContext);
        assertEquals(CamelHealthMainListener.REGISTRY_ID, registry.getId());
        assertTrue(registry.getCheck("context").isPresent());
        assertTrue(registry.getRepository("routes").isPresent());
        assertTrue(registry.getRepository("consumers").isPresent());
        // producers are disabled by default, as with camel-main
        assertFalse(registry.getRepository("producers").orElseThrow().isEnabled());
        assertTrue(HealthCheckHelper.invoke(camelContext).stream()
            .anyMatch(result -> result.getCheck().getId().equals("inventory")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void healthReportsCamelChecks() {
        Map<String, Object> health = client.toBlocking().retrieve("/health", Map.class);
        assertEquals("UP", health.get("status"));

        Map<String, Object> details = (Map<String, Object>) health.get("details");
        Map<String, Object> camel = (Map<String, Object>) details.get(CamelHealthIndicator.INDICATOR_NAME);
        assertEquals("UP", camel.get("status"));
        Map<String, Object> checks = (Map<String, Object>) camel.get("details");
        assertEquals("UP", ((Map<String, Object>) checks.get("context")).get("status"));
        assertEquals("UP", ((Map<String, Object>) checks.get("route:orders")).get("status"));
        Map<String, Object> inventoryCheck = (Map<String, Object>) checks.get("inventory");
        assertEquals("UP", inventoryCheck.get("status"));
        assertEquals("42", inventoryCheck.get("items"));
        // the details of a check do not replace its status
        assertEquals("UP", inventoryCheck.get("status"));

        assertTrue(details.containsKey(CamelLivenessHealthIndicator.INDICATOR_NAME));
    }

    @Test
    @SuppressWarnings("unchecked")
    void downCheckMakesHealthDown() {
        inventory.available = false;

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client.toBlocking().retrieve("/health/readiness", Map.class));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatus());
        Map<String, Object> health = e.getResponse().getBody(Map.class).orElseThrow();
        Map<String, Object> camel = (Map<String, Object>) ((Map<String, Object>) health.get("details")).get(CamelHealthIndicator.INDICATOR_NAME);
        assertEquals("DOWN", camel.get("status"));
        Map<String, Object> inventoryCheck = (Map<String, Object>) ((Map<String, Object>) camel.get("details")).get("inventory");
        assertEquals("DOWN", inventoryCheck.get("status"));
        assertEquals("Out of stock", inventoryCheck.get("message"));

        // custom checks are readiness checks by default, so the application stays live
        Map<String, Object> liveness = client.toBlocking().retrieve("/health/liveness", Map.class);
        assertEquals("UP", liveness.get("status"));
        Map<String, Object> livenessDetails = (Map<String, Object>) liveness.get("details");
        assertTrue(livenessDetails.containsKey(CamelLivenessHealthIndicator.INDICATOR_NAME));
        assertFalse(livenessDetails.containsKey(CamelHealthIndicator.INDICATOR_NAME));
    }

    @Test
    @SuppressWarnings("unchecked")
    void unknownCheckMakesReadinessDown() {
        // for example a route that the supervising route controller is restarting
        inventory.state = HealthCheck.State.UNKNOWN;

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client.toBlocking().retrieve("/health/readiness", Map.class));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatus());
        Map<String, Object> health = e.getResponse().getBody(Map.class).orElseThrow();
        Map<String, Object> camel = (Map<String, Object>) ((Map<String, Object>) health.get("details")).get(CamelHealthIndicator.INDICATOR_NAME);
        assertEquals("DOWN", camel.get("status"));
        Map<String, Object> inventoryCheck = (Map<String, Object>) ((Map<String, Object>) camel.get("details")).get("inventory");
        assertEquals("UNKNOWN", inventoryCheck.get("status"));

        // an UNKNOWN check does not make the application not live
        assertEquals("UP", client.toBlocking().retrieve("/health/liveness", Map.class).get("status"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void throwingCheckIsDown() {
        paymentGateway.failure = new IllegalStateException("Connection refused: payments.internal:5432");

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client.toBlocking().retrieve("/health/readiness", Map.class));
        // DOWN, rather than a server error
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatus());
        Map<String, Object> health = e.getResponse().getBody(Map.class).orElseThrow();
        Map<String, Object> camel = (Map<String, Object>) ((Map<String, Object>) health.get("details")).get(CamelHealthIndicator.INDICATOR_NAME);
        assertEquals("DOWN", camel.get("status"));
        Map<String, Object> checks = (Map<String, Object>) camel.get("details");
        Map<String, Object> gateway = (Map<String, Object>) checks.get("payment-gateway");
        assertEquals("DOWN", gateway.get("status"));
        // with the full exposure level the error message is reported
        assertEquals("java.lang.IllegalStateException: Connection refused: payments.internal:5432", gateway.get("error"));
        // the other checks are still reported
        assertEquals("UP", ((Map<String, Object>) checks.get("inventory")).get("status"));
    }

    /**
     * A check that throws instead of returning a result.
     */
    @Singleton
    @Requires(property = "spec.name", value = "CamelHealthIndicatorTest")
    static class PaymentGatewayHealthCheck extends AbstractHealthCheck {

        volatile RuntimeException failure;

        PaymentGatewayHealthCheck() {
            super("payment-gateway");
        }

        @Override
        public Result call(Map<String, Object> options) {
            RuntimeException e = failure;
            if (e != null) {
                throw e;
            }
            return super.call(options);
        }

        @Override
        protected void doCall(HealthCheckResultBuilder builder, Map<String, Object> options) {
            builder.up();
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelHealthIndicatorTest")
    static class InventoryHealthCheck extends AbstractHealthCheck {

        volatile boolean available = true;
        volatile HealthCheck.State state;

        InventoryHealthCheck() {
            super("inventory");
        }

        @Override
        protected void doCall(HealthCheckResultBuilder builder, Map<String, Object> options) {
            builder.detail("items", 42);
            builder.detail("status", "overridden");
            if (state != null) {
                builder.state(state);
            } else if (available) {
                builder.up();
            } else {
                builder.message("Out of stock").down();
            }
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelHealthIndicatorTest")
    static class OrderRoutes extends RouteBuilder {

        @Override
        public void configure() {
            from("direct:orders").routeId("orders").log("${body}");
        }
    }
}
