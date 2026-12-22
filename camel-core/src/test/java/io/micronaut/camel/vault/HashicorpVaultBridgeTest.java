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
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.order.Ordered;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.main.BaseMainSupport;
import org.apache.camel.main.HashicorpVaultConfigurationProperties;
import org.apache.camel.main.MainListenerSupport;
import org.apache.camel.main.SimpleMain;
import org.apache.camel.vault.HashicorpVaultConfiguration;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void theTokenIsNotSentWhenTheServerIsSelectedInCode() {
        for (String option : List.of("host", "port", "scheme", "namespace", "cloud")) {
            HashicorpVaultConfiguration hashicorp = hashicorp(Map.of(InCode.OPTION, option));
            assertNull(hashicorp.getToken(), option);
        }
        // a scheme set in code is not combined with the host and token of the Micronaut Vault client
        HashicorpVaultConfiguration scheme = hashicorp(Map.of(InCode.OPTION, "scheme"));
        assertNull(scheme.getHost());
        assertEquals("http", scheme.getScheme());
    }

    /**
     * Sets one option that selects the Vault server in code, before the bridge runs.
     */
    @Singleton
    @Requires(property = InCode.OPTION)
    static class InCode extends MainListenerSupport {
        static final String OPTION = "test.vault.in-code";

        private final String option;

        InCode(@Value("${" + OPTION + "}") String option) {
            this.option = option;
        }

        @Override
        public void beforeInitialize(BaseMainSupport main) {
            HashicorpVaultConfigurationProperties hashicorp = main.configure().vault().hashicorp();
            switch (option) {
                case "host" -> hashicorp.setHost("other-vault.example.com");
                case "port" -> hashicorp.setPort("8201");
                case "scheme" -> hashicorp.setScheme("http");
                case "namespace" -> hashicorp.setNamespace("team-b");
                case "cloud" -> hashicorp.setCloud(true);
                default -> throw new IllegalArgumentException(option);
            }
        }
    }

    @Test
    void theTokenIsNotSentToAServerThatOnlyCamelsPropertiesSelect() {
        HashicorpVaultConfiguration hashicorp = hashicorp(Map.of(Later.WHEN, "camel-property"));

        assertEquals("other-vault.example.com", hashicorp.getHost());
        assertNull(hashicorp.getToken());
    }

    @Test
    void anotherServerSelectedLaterGetsNoTokenWhateverTheOrderOfTheListeners() throws Exception {
        for (boolean bridgeFirst : new boolean[] {true, false}) {
            for (Stage stage : Stage.values()) {
                String when = stage + (bridgeFirst ? ", after the bridge" : ", before the bridge");
                HashicorpVaultConfiguration hashicorp = selectAnotherServer(stage, bridgeFirst);

                // the server selected in code keeps its precedence, and does not get the token of the Micronaut Vault client
                assertEquals("other-vault.example.com", hashicorp.getHost(), when);
                assertNull(hashicorp.getToken(), when);
            }
        }
    }

    @Test
    void theTokenIsGivenOnlyWhileTheServerIsTheOneOfTheMicronautVaultClient() throws Exception {
        try (ApplicationContext context = vaultClient(); CamelContext camel = new DefaultCamelContext()) {
            SimpleMain main = start(context, camel);
            HashicorpVaultConfiguration hashicorp = camel.getVaultConfiguration().hashicorp();

            hashicorp.setPort("8201");
            assertNull(hashicorp.getToken());
            hashicorp.setPort("8200");
            assertEquals("s3cret", hashicorp.getToken());
            main.stop();
        }
    }

    @Test
    void theServerCannotChangeOnceCamelHasTheToken() throws Exception {
        try (ApplicationContext context = vaultClient(); CamelContext camel = new DefaultCamelContext()) {
            SimpleMain main = start(context, camel);
            HashicorpVaultConfiguration hashicorp = camel.getVaultConfiguration().hashicorp();

            // as Camel does: the token, then the server it connects to with it
            assertEquals("s3cret", hashicorp.getToken());
            assertThrows(IllegalStateException.class, () -> hashicorp.setHost("other-vault.example.com"));
            assertThrows(IllegalStateException.class, () -> hashicorp.setPort("8201"));
            assertThrows(IllegalStateException.class, () -> hashicorp.setScheme("http"));
            assertThrows(IllegalStateException.class, () -> hashicorp.setNamespace("other"));
            assertThrows(IllegalStateException.class, () -> hashicorp.setCloud(true));
            hashicorp.setHost("vault.example.com");
            assertEquals("vault.example.com", hashicorp.getHost());
            assertEquals("8200", hashicorp.getPort());
            assertEquals("https", hashicorp.getScheme());
            // a token set for Camel itself takes precedence
            hashicorp.setToken("camel-token");
            assertEquals("camel-token", hashicorp.getToken());
            main.stop();
        }
    }

    @Test
    void aConcurrentChangeOfTheServerNeverComesBetweenTheTokenAndItsServer() throws Exception {
        try (ApplicationContext context = vaultClient(); CamelContext camel = new DefaultCamelContext()) {
            SimpleMain main = start(context, camel);
            HashicorpVaultConfiguration hashicorp = camel.getVaultConfiguration().hashicorp();
            CountDownLatch selected = new CountDownLatch(1);
            CountDownLatch go = new CountDownLatch(1);
            AtomicInteger changes = new AtomicInteger();
            AtomicReference<IllegalStateException> rejected = new AtomicReference<>();
            AtomicBoolean stop = new AtomicBoolean();
            Thread writer = new Thread(() -> {
                hashicorp.setHost("other-vault.example.com");
                selected.countDown();
                try {
                    assertTrue(go.await(10, TimeUnit.SECONDS));
                    // until the options refuse to select another server, which they do once Camel has the token
                    while (!stop.get()) {
                        hashicorp.setHost("vault.example.com");
                        hashicorp.setHost("other-vault.example.com");
                        changes.incrementAndGet();
                    }
                } catch (IllegalStateException e) {
                    rejected.set(e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "writer");
            writer.start();
            try {
                assertTrue(selected.await(10, TimeUnit.SECONDS));
                assertNull(hashicorp.getToken(), "the server the writer selected gets no token");
                go.countDown();

                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (rejected.get() == null && writer.isAlive()) {
                    assertTrue(System.nanoTime() < deadline, "Camel never got the token while the writer changed the server");
                    // as Camel does: the token, then the server it connects to with it
                    String token = hashicorp.getToken();
                    String host = hashicorp.getHost();
                    assertFalse("s3cret".equals(token) && !"vault.example.com".equals(host), host + " got the token");
                }
            } finally {
                // the writer stops however the reader ends
                stop.set(true);
                go.countDown();
                writer.join(TimeUnit.SECONDS.toMillis(10));
            }
            assertFalse(writer.isAlive(), "the writer did not stop");

            // the writer changed the server while Camel read the options, until Camel got the token
            assertNotNull(rejected.get(), "the writer was never refused a change of the server");
            assertTrue(rejected.get().getMessage().contains("can no longer select another server"), rejected.get().getMessage());
            assertEquals("vault.example.com", hashicorp.getHost());
            assertEquals("s3cret", hashicorp.getToken());
            main.stop();
        }
    }

    @Test
    void anEarlierBeanListenerThatKeptTheOptionsConfiguresTheServerCamelUses() {
        HashicorpVaultConfiguration hashicorp = hashicorp(Map.of(Later.WHEN, EarlyBeanListener.WHEN));

        assertEquals("other-vault.example.com", hashicorp.getHost());
        assertNull(hashicorp.getToken());
    }

    /**
     * Keeps the HashiCorp Vault options of camel-main when the bootstrap is created, as the first bean listener,
     * and selects another server through them once Camel is configured.
     */
    @Singleton
    @Requires(property = Later.WHEN, value = EarlyBeanListener.WHEN)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    static class EarlyBeanListener extends MainListenerSupport implements BeanCreatedEventListener<BaseMainSupport> {
        static final String WHEN = "bean-listener";

        private @Nullable HashicorpVaultConfiguration retained;

        @Override
        public BaseMainSupport onCreated(BeanCreatedEvent<BaseMainSupport> event) {
            retained = event.getBean().configure().vault().hashicorp();
            return event.getBean();
        }

        @Override
        public void afterConfigure(BaseMainSupport main) {
            if (retained != null) {
                retained.setHost("other-vault.example.com");
            }
        }
    }

    @Test
    void aListenerThatKeptTheOptionsFromBeforeTheBridgeConfiguresTheServerCamelUses() {
        HashicorpVaultConfiguration hashicorp = hashicorp(Map.of(Later.WHEN, "retained"));

        assertEquals("other-vault.example.com", hashicorp.getHost());
        assertNull(hashicorp.getToken());
    }

    private static SimpleMain start(ApplicationContext context, CamelContext camel) throws Exception {
        SimpleMain main = new SimpleMain(camel);
        HashicorpVaultBridge.install(main);
        main.addMainListener(new HashicorpVaultBridge(context.getEnvironment()));
        main.start();
        return main;
    }

    /**
     * When a listener selects another Vault server.
     */
    private enum Stage {
        BEFORE_CONFIGURE, AFTER_CONFIGURE, BEFORE_START, AFTER_START
    }

    private static HashicorpVaultConfiguration selectAnotherServer(Stage stage, boolean bridgeFirst) throws Exception {
        try (ApplicationContext context = vaultClient(); CamelContext camel = new DefaultCamelContext()) {
            SimpleMain main = new SimpleMain(camel);
            HashicorpVaultBridge.install(main);
            MainListenerSupport selector = new MainListenerSupport() {
                @Override
                public void beforeConfigure(BaseMainSupport main) {
                    if (stage == Stage.BEFORE_CONFIGURE) {
                        main.configure().vault().hashicorp().setHost("other-vault.example.com");
                    }
                }

                @Override
                public void afterConfigure(BaseMainSupport main) {
                    select(main, Stage.AFTER_CONFIGURE);
                }

                @Override
                public void beforeStart(BaseMainSupport main) {
                    select(main, Stage.BEFORE_START);
                }

                @Override
                public void afterStart(BaseMainSupport main) {
                    select(main, Stage.AFTER_START);
                }

                private void select(BaseMainSupport main, Stage now) {
                    if (stage == now) {
                        main.getCamelContext().getVaultConfiguration().hashicorp().setHost("other-vault.example.com");
                    }
                }
            };
            HashicorpVaultBridge bridge = new HashicorpVaultBridge(context.getEnvironment());
            main.addMainListener(bridgeFirst ? bridge : selector);
            main.addMainListener(bridgeFirst ? selector : bridge);
            main.start();
            HashicorpVaultConfiguration hashicorp = camel.getVaultConfiguration().hashicorp();
            HashicorpVaultConfiguration copy = new HashicorpVaultConfiguration();
            copy.setHost(hashicorp.getHost());
            copy.setToken(hashicorp.getToken());
            main.stop();
            return copy;
        }
    }

    private static ApplicationContext vaultClient() {
        ApplicationContext context = ApplicationContext.builder()
            .properties(Map.of("vault.client.uri", "https://vault.example.com:8200", "vault.client.token", "s3cret"))
            .build();
        context.getEnvironment().start();
        return context;
    }

    /**
     * Selects another Vault server in Camel's own properties, or through the options it kept before the bridge ran.
     */
    @Singleton
    @Requires(property = Later.WHEN)
    static class Later extends MainListenerSupport {
        static final String WHEN = "test.vault.later";

        private final String when;
        private @Nullable HashicorpVaultConfiguration retained;

        Later(@Value("${" + WHEN + "}") String when) {
            this.when = when;
        }

        @Override
        public void beforeInitialize(BaseMainSupport main) {
            if (when.equals("camel-property")) {
                main.getCamelContext().getPropertiesComponent().addInitialProperty("camel.vault.hashicorp.host", "other-vault.example.com");
            } else if (when.equals("retained")) {
                retained = main.configure().vault().hashicorp();
            }
        }

        @Override
        public void afterConfigure(BaseMainSupport main) {
            if (retained != null) {
                retained.setHost("other-vault.example.com");
            }
        }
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
