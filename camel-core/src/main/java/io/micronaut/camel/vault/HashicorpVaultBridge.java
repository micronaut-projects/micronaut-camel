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

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.core.annotation.Internal;
import jakarta.inject.Singleton;
import org.apache.camel.component.hashicorp.vault.HashicorpVaultComponent;
import org.apache.camel.main.BaseMainSupport;
import org.apache.camel.main.HashicorpVaultConfigurationProperties;
import org.apache.camel.main.MainConfigurationProperties;
import org.apache.camel.main.MainListenerSupport;
import org.apache.camel.main.VaultConfigurationProperties;
import org.apache.camel.spi.PropertiesComponent;
import org.apache.camel.vault.HashicorpVaultConfiguration;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Configures Camel's HashiCorp Vault support, used by {@code {{hashicorp:...}}} placeholders and the
 * {@code hashicorp-vault} component, from the Micronaut Vault client configuration
 * ({@code vault.client.uri} and {@code vault.client.token}), when {@code camel-hashicorp-vault} is on the classpath.
 *
 * <p>camel-main binds the {@code camel.vault.hashicorp.*} options only after this listener runs, so
 * the listener cannot see them in the main configuration. It reads them from the sources that camel-main
 * binds them from instead, the Micronaut environment and Camel's properties: when any option that selects
 * the Vault server ({@code host}, {@code port}, {@code scheme}, {@code cloud} or {@code namespace}) is set,
 * Camel talks to a server of its own and the listener copies nothing. It also copies nothing when any of
 * these options is set in code before Camel is configured.</p>
 *
 * <p>Otherwise it selects the server of the Micronaut Vault client, and Camel reads the token of the client
 * only while its options still select that server, whenever it reads it: a server that a listener or an
 * option selects later, in any order and at any stage of the startup, never gets the token, and keeps
 * the precedence that Camel gives it. A token set for Camel itself takes precedence over the one of the
 * client.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Internal
@Requires(classes = HashicorpVaultComponent.class)
@Requires(property = HashicorpVaultBridge.URI)
final class HashicorpVaultBridge extends MainListenerSupport {

    static final String URI = "vault.client.uri";
    static final String TOKEN = "vault.client.token";
    static final String CAMEL_PREFIX = "camel.vault.hashicorp.";
    /**
     * The {@code camel.vault.hashicorp.*} options that select the Vault server Camel talks to.
     */
    static final List<String> CONNECTION_OPTIONS = List.of("host", "port", "scheme", "cloud", "namespace");

    private static final Logger LOG = LoggerFactory.getLogger(HashicorpVaultBridge.class);
    private static final int HTTPS_PORT = 443;
    private static final int HTTP_PORT = 80;

    private final Environment environment;

    HashicorpVaultBridge(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void beforeConfigure(BaseMainSupport main) {
        PropertiesComponent properties = main.getCamelContext().getPropertiesComponent();
        for (String option : CONNECTION_OPTIONS) {
            // the sources that camel-main binds the options from, which include the Micronaut environment
            if (environment.containsProperty(CAMEL_PREFIX + option) || properties.resolveProperty(CAMEL_PREFIX + option).isPresent()) {
                LOG.debug("{}{} is set: Camel's HashiCorp Vault support does not use the Micronaut Vault client configuration", CAMEL_PREFIX, option);
                return;
            }
        }
        HashicorpVaultConfigurationProperties hashicorp = main.configure().vault().hashicorp();
        if (selectsServer(hashicorp)) {
            LOG.debug("The HashiCorp Vault server of Camel is configured in code: Camel's HashiCorp Vault support does not use the Micronaut Vault client configuration");
            return;
        }
        URI uri = environment.getRequiredProperty(URI, URI.class);
        String host = uri.getHost();
        if (host == null) {
            LOG.warn("{} has no host: Camel's HashiCorp Vault support does not use the Micronaut Vault client configuration", URI);
            return;
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : null;
        int port = port(uri.getPort(), scheme);
        String token = environment.getProperty(TOKEN, String.class).orElse(null);
        Server server = new Server(host, scheme, port != -1 ? String.valueOf(port) : null);
        HashicorpVaultConfigurationProperties bridged = token != null ? bridge(main.configure(), hashicorp, server, token) : hashicorp;
        if (bridged == null) {
            return;
        }
        bridged.setHost(host);
        if (scheme != null) {
            bridged.setScheme(scheme);
        }
        if (server.port() != null) {
            bridged.setPort(server.port());
        }
    }

    /**
     * Replaces the HashiCorp Vault options of camel-main with ones that give Camel the token of the Micronaut
     * Vault client while they select its server, keeping the options already set.
     *
     * @param main      The main configuration
     * @param hashicorp The HashiCorp Vault options of camel-main
     * @param server    The server of the Micronaut Vault client
     * @param token     The token of the Micronaut Vault client
     * @return The options that replace them, or {@code null} if camel-main does not let them be replaced
     */
    private static @Nullable HashicorpVaultConfigurationProperties bridge(MainConfigurationProperties main,
                                                                           HashicorpVaultConfigurationProperties hashicorp,
                                                                           Server server, String token) {
        VarHandle field = BridgedOptions.FIELD;
        if (field == null) {
            LOG.warn("camel-main does not let the HashiCorp Vault options be replaced: Camel's HashiCorp Vault support does not use the Micronaut Vault client configuration");
            return null;
        }
        BridgedOptions bridged = new BridgedOptions(main, server, token);
        bridged.setToken(hashicorp.getToken());
        bridged.setRefreshEnabled(hashicorp.isRefreshEnabled());
        bridged.setRefreshPeriod(hashicorp.getRefreshPeriod());
        bridged.setSecrets(hashicorp.getSecrets());
        field.set(main.vault(), bridged);
        return bridged;
    }

    /**
     * @param hashicorp The HashiCorp Vault options of Camel, as configured in code
     * @return Whether they select a Vault server: any of the options that select it, not only the host, as
     * a scheme, port, namespace or HCP Cloud set without a host would otherwise apply to the server of
     * the Micronaut Vault client, which would get its token over a connection it did not configure
     */
    static boolean selectsServer(HashicorpVaultConfiguration hashicorp) {
        return hashicorp.getHost() != null
            || hashicorp.getPort() != null
            || hashicorp.getScheme() != null
            || hashicorp.getNamespace() != null
            || hashicorp.isCloud();
    }

    /**
     * The port of the Vault server: the port of the URI, or the default port of its scheme, as Camel
     * would otherwise use its own default port.
     *
     * @param port The port of the URI, {@code -1} if it has none
     * @param scheme The scheme of the URI in lower case, if any
     * @return The port, {@code -1} if it is not known
     */
    static int port(int port, @Nullable String scheme) {
        if (port != -1) {
            return port;
        }
        if ("https".equals(scheme)) {
            return HTTPS_PORT;
        }
        if ("http".equals(scheme)) {
            return HTTP_PORT;
        }
        return -1;
    }

    /**
     * The server of the Micronaut Vault client.
     *
     * @param host   The host
     * @param scheme The scheme, if any
     * @param port   The port, if any
     */
    record Server(String host, @Nullable String scheme, @Nullable String port) {

        /**
         * @param hashicorp The HashiCorp Vault options of Camel
         * @return Whether they select this server
         */
        boolean isSelectedBy(HashicorpVaultConfiguration hashicorp) {
            return host.equals(hashicorp.getHost())
                && Objects.equals(scheme, hashicorp.getScheme())
                && Objects.equals(port, hashicorp.getPort())
                && hashicorp.getNamespace() == null
                && !hashicorp.isCloud();
        }
    }

    /**
     * The HashiCorp Vault options of camel-main, whose token is the one of the Micronaut Vault client while they
     * select its server, unless a token is set for Camel itself. Camel reads the token whenever it talks to the
     * server, so the check applies to the options as they are then.
     */
    static final class BridgedOptions extends HashicorpVaultConfigurationProperties {

        // the field of camel-main's vault options that holds the HashiCorp Vault options, which it has no setter for
        static final @Nullable VarHandle FIELD = field();

        private final Server server;
        private final String clientToken;

        BridgedOptions(MainConfigurationProperties parent, Server server, String clientToken) {
            super(parent);
            this.server = server;
            this.clientToken = clientToken;
        }

        @Override
        public @Nullable String getToken() {
            String token = super.getToken();
            if (token != null) {
                return token;
            }
            return server.isSelectedBy(this) ? clientToken : null;
        }

        private static @Nullable VarHandle field() {
            try {
                return MethodHandles.privateLookupIn(VaultConfigurationProperties.class, MethodHandles.lookup())
                    .findVarHandle(VaultConfigurationProperties.class, "hashicorp", HashicorpVaultConfigurationProperties.class);
            } catch (ReflectiveOperationException | SecurityException e) {
                return null;
            }
        }
    }
}
