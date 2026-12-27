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
import org.apache.camel.health.HealthCheck;
import org.apache.camel.health.HealthCheckResultBuilder;
import org.apache.camel.impl.health.AbstractHealthCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The health indicators with Camel's default exposure level.
 */
@MicronautTest
@Property(name = "spec.name", value = "CamelHealthDefaultExposureTest")
@Property(name = "endpoints.health.details-visible", value = "ANONYMOUS")
class CamelHealthDefaultExposureTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    DatabaseHealthCheck database;

    @AfterEach
    void reset() {
        database.state = HealthCheck.State.UP;
        database.failure = null;
    }

    @Test
    @SuppressWarnings("unchecked")
    void unknownCheckIsNotHiddenByTheExposureLevel() {
        // with the default exposure level Camel only returns the DOWN checks, or the first check
        database.state = HealthCheck.State.UNKNOWN;

        Map<String, Object> camel = readinessFailure();
        assertEquals("DOWN", camel.get("status"));
        Map<String, Object> checks = (Map<String, Object>) camel.get("details");
        assertEquals("UNKNOWN", ((Map<String, Object>) checks.get("database")).get("status"));
        // the checks that are UP are not reported
        assertFalse(checks.containsKey("context"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void errorMessagesAreNotDisclosed() {
        database.failure = new IllegalStateException("FATAL: password authentication failed for user \"orders\"");

        Map<String, Object> camel = readinessFailure();
        Map<String, Object> check = (Map<String, Object>) ((Map<String, Object>) camel.get("details")).get("database");
        assertEquals("DOWN", check.get("status"));
        assertEquals(IllegalStateException.class.getName(), check.get("error"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readinessFailure() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client.toBlocking().retrieve("/health/readiness", Map.class));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatus());
        Map<String, Object> health = e.getResponse().getBody(Map.class).orElseThrow();
        return (Map<String, Object>) ((Map<String, Object>) health.get("details")).get(CamelHealthIndicator.INDICATOR_NAME);
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelHealthDefaultExposureTest")
    static class DatabaseHealthCheck extends AbstractHealthCheck {

        volatile HealthCheck.State state = HealthCheck.State.UP;
        volatile RuntimeException failure;

        DatabaseHealthCheck() {
            super("database");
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
            builder.state(state);
        }
    }
}
