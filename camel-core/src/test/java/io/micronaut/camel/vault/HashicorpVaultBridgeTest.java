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
package io.micronaut.camel.vault;

import io.micronaut.context.ApplicationContext;
import org.apache.camel.CamelContext;
import org.apache.camel.vault.HashicorpVaultConfiguration;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class HashicorpVaultBridgeTest {

    @Test
    void theTokenIsNotSentToAnotherVaultHost() {
        HashicorpVaultConfiguration hashicorp = hashicorp(Map.of(
            "camel.vault.hashicorp.host", "other-vault.example.com"));

        assertEquals("other-vault.example.com", hashicorp.getHost());
        assertNotEquals("s3cret", hashicorp.getToken());
        assertNull(hashicorp.getToken());
    }

    @Test
    void theTokenIsNotSentToAnotherVaultPortOrNamespace() {
        assertNull(hashicorp(Map.of("camel.vault.hashicorp.port", "8201")).getToken());
        assertNull(hashicorp(Map.of("camel.vault.hashicorp.scheme", "http")).getToken());
        assertNull(hashicorp(Map.of("camel.vault.hashicorp.namespace", "team-b")).getToken());
        assertNull(hashicorp(Map.of("camel.vault.hashicorp.cloud", "true")).getToken());
    }

    @Test
    void anExplicitCamelTokenTakesPrecedence() {
        HashicorpVaultConfiguration hashicorp = hashicorp(Map.of("camel.vault.hashicorp.token", "camel-token"));

        assertEquals("vault.example.com", hashicorp.getHost());
        assertEquals("camel-token", hashicorp.getToken());
    }

    @Test
    void aPortlessUriUsesTheDefaultPortOfItsScheme() {
        HashicorpVaultConfiguration https = hashicorp(Map.of("vault.client.uri", "https://vault.example.com"));
        assertEquals("443", https.getPort());
        assertEquals("https", https.getScheme());
        assertEquals("s3cret", https.getToken());

        HashicorpVaultConfiguration http = hashicorp(Map.of("vault.client.uri", "http://vault.example.com"));
        assertEquals("80", http.getPort());
        assertEquals("http", http.getScheme());
    }

    @Test
    void defaultPorts() {
        assertEquals(8200, HashicorpVaultBridge.port(8200, "https"));
        assertEquals(443, HashicorpVaultBridge.port(-1, "https"));
        assertEquals(80, HashicorpVaultBridge.port(-1, "http"));
        assertEquals(-1, HashicorpVaultBridge.port(-1, null));
    }

    private static HashicorpVaultConfiguration hashicorp(Map<String, Object> properties) {
        Map<String, Object> all = new HashMap<>();
        all.put("vault.client.uri", "https://vault.example.com:8200");
        all.put("vault.client.token", "s3cret");
        all.putAll(properties);
        try (ApplicationContext context = ApplicationContext.run(all)) {
            HashicorpVaultConfiguration hashicorp = context.getBean(CamelContext.class).getVaultConfiguration().hashicorp();
            HashicorpVaultConfiguration copy = new HashicorpVaultConfiguration();
            copy.setHost(hashicorp.getHost());
            copy.setPort(hashicorp.getPort());
            copy.setScheme(hashicorp.getScheme());
            copy.setToken(hashicorp.getToken());
            return copy;
        }
    }
}
