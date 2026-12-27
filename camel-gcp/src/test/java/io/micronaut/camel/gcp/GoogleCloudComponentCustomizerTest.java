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
package io.micronaut.camel.gcp;

import com.google.auth.oauth2.GoogleCredentials;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.gcp.GoogleCloudConfiguration;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.component.google.bigquery.GoogleBigQueryComponent;
import org.apache.camel.component.google.pubsub.GooglePubsubComponent;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The credentials of {@code gcp.credentials.*}, and the project looked up once.
 */
class GoogleCloudComponentCustomizerTest {

    private static final AtomicInteger PROJECT_LOOKUPS = new AtomicInteger();

    @Test
    void theComponentsUseTheKeyFileOfTheApplication() {
        try (ApplicationContext context = run(Map.of("gcp.credentials.location", "/secrets/service-account.json"))) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            assertEquals("file:/secrets/service-account.json",
                camelContext.getComponent("google-pubsub", GooglePubsubComponent.class).getServiceAccountKey());
        }
    }

    @Test
    void theComponentsUseTheEncodedKeyOfTheApplication() {
        String key = Base64.getEncoder().encodeToString("{\"type\":\"service_account\"}".getBytes(UTF_8));
        try (ApplicationContext context = run(Map.of("gcp.credentials.encoded-key", key))) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            assertEquals("base64:" + key, camelContext.getComponent("google-pubsub", GooglePubsubComponent.class).getServiceAccountKey());
        }
    }

    @Test
    void theCamelOptionTakesPrecedenceOverTheCredentials() {
        try (ApplicationContext context = run(Map.of(
            "gcp.credentials.location", "/secrets/service-account.json",
            "camel.component.google-pubsub.service-account-key", "file:/secrets/pubsub.json"))) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            assertEquals("file:/secrets/pubsub.json",
                camelContext.getComponent("google-pubsub", GooglePubsubComponent.class).getServiceAccountKey());
        }
    }

    @Test
    void withoutCredentialsTheComponentsUseThoseOfTheEnvironment() {
        try (ApplicationContext context = run(Map.of(
            "gcp.credentials.location", "/secrets/service-account.json",
            "gcp.credentials.enabled", "false"))) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            assertNull(camelContext.getComponent("google-pubsub", GooglePubsubComponent.class).getServiceAccountKey());
        }
    }

    @Test
    void bothKeysAreRejected() {
        String key = Base64.getEncoder().encodeToString("{\"type\":\"service_account\"}".getBytes(UTF_8));
        try (ApplicationContext context = run(Map.of(
            "gcp.credentials.location", "/secrets/service-account.json",
            "gcp.credentials.encoded-key", key))) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            Exception e = assertThrows(Exception.class, () -> camelContext.getComponent("google-pubsub"));

            assertTrue(causes(e).anyMatch(ConfigurationException.class::isInstance), "rejected: " + e);
            // the application never asked Micronaut GCP for its credentials, which rejects them too
            assertTrue(context.getActiveBeanRegistrations(GoogleCredentials.class).isEmpty());
        }
    }

    @Test
    void theProjectIsLookedUpOnce() {
        PROJECT_LOOKUPS.set(0);
        try (ApplicationContext context = run(Map.of("spec.name", "GoogleCloudComponentCustomizerTest.lookups"))) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            assertNull(camelContext.getComponent("google-bigquery", GoogleBigQueryComponent.class).getProjectId());
            camelContext.getComponent("google-bigquery-sql");
            assertEquals("none", camelContext.resolvePropertyPlaceholders("{{gcp.project-id:none}}"));
            assertEquals("none", camelContext.resolvePropertyPlaceholders("{{gcp.project-id:none}}"));

            assertEquals(1, PROJECT_LOOKUPS.get());
        }
    }

    private static Stream<Throwable> causes(Throwable e) {
        return Stream.iterate(e, Objects::nonNull, Throwable::getCause);
    }

    private static ApplicationContext run(Map<String, Object> properties) {
        Map<String, Object> all = new HashMap<>(properties);
        all.putIfAbsent("spec.name", "GoogleCloudComponentCustomizerTest");
        return ApplicationContext.run(all);
    }

    @Factory
    @Requires(property = "spec.name", value = "GoogleCloudComponentCustomizerTest.lookups")
    static class Configurations {

        /**
         * A configuration that finds no project, as outside Google Cloud, and counts the lookups,
         * which then each wait for the metadata server of Compute Engine.
         */
        @Singleton
        @Replaces(GoogleCloudConfiguration.class)
        GoogleCloudConfiguration googleCloudConfiguration() {
            return new GoogleCloudConfiguration() {
                @Override
                public String getProjectId() {
                    PROJECT_LOOKUPS.incrementAndGet();
                    throw new ConfigurationException(NO_PROJECT_ID_MESSAGE);
                }
            };
        }
    }
}
