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
import org.apache.camel.main.MainListenerSupport;
import org.apache.camel.spi.PropertiesComponent;
import org.apache.camel.vault.HashicorpVaultConfiguration;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
 * Camel talks to a server of its own and the listener copies nothing, so that the token of the Micronaut
 * Vault client is never sent to another server. It also copies nothing when any of these options is set in
 * code before Camel is configured.</p>
 *
 * <p>The listener gives the options to camel-main as initial properties, which it binds with the others once
 * every listener has configured Camel, so that the server and the token stay together whatever the order of
 * the listeners. A listener that selects another server once Camel is configured gets no token: the token is
 * removed before the routes start.</p>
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
    // the server that the token of the Micronaut Vault client was given to Camel for, if it was
    private volatile @Nullable Server bridged;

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
        String token = hashicorp.getToken() == null && properties.resolveProperty(CAMEL_PREFIX + "token").isEmpty()
            ? environment.getProperty(TOKEN, String.class).orElse(null)
            : null;
        // camel-main binds these with the other camel.vault.hashicorp options, after every listener has configured
        // Camel, and before any option can resolve a secret: the server that a listener selects in code meanwhile
        // is replaced together with the token, rather than getting the token
        main.addInitialProperty(CAMEL_PREFIX + "host", host);
        if (scheme != null) {
            main.addInitialProperty(CAMEL_PREFIX + "scheme", scheme);
        }
        if (port != -1) {
            main.addInitialProperty(CAMEL_PREFIX + "port", String.valueOf(port));
        }
        if (token != null) {
            main.addInitialProperty(CAMEL_PREFIX + "token", token);
            bridged = new Server(host, scheme, port != -1 ? String.valueOf(port) : null, token);
        }
    }

    @Override
    public void afterConfigure(BaseMainSupport main) {
        keepTokenWithItsServer(main);
    }

    @Override
    public void beforeStart(BaseMainSupport main) {
        keepTokenWithItsServer(main);
    }

    /**
     * Removes the token of the Micronaut Vault client from Camel's HashiCorp Vault options if a listener has
     * selected another server since Camel bound them, before the routes start and resolve their secrets.
     *
     * @param main The Camel main
     */
    private void keepTokenWithItsServer(BaseMainSupport main) {
        Server server = bridged;
        if (server == null) {
            return;
        }
        HashicorpVaultConfiguration hashicorp = main.getCamelContext().getVaultConfiguration().hashicorp();
        if (server.token().equals(hashicorp.getToken()) && !server.isSelectedBy(hashicorp)) {
            LOG.warn("Another HashiCorp Vault server was selected after Camel was configured: Camel does not get the token of the Micronaut Vault client");
            hashicorp.setToken(null);
            bridged = null;
        }
    }

    /**
     * @param hashicorp The HashiCorp Vault options of Camel, as configured in code
     * @return Whether they select a Vault server: any of the options that select it, not only the host, as
     * a scheme, port, namespace or HCP Cloud set without a host would otherwise apply to the server of
     * the Micronaut Vault client, which would get its token over a connection it did not configure
     */
    static boolean selectsServer(HashicorpVaultConfigurationProperties hashicorp) {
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
     * A Vault server that Camel got the token of the Micronaut Vault client for.
     *
     * @param host   The host
     * @param scheme The scheme, if any
     * @param port   The port, if any
     * @param token  The token
     */
    private record Server(String host, @Nullable String scheme, @Nullable String port, String token) {

        /**
         * @param hashicorp The HashiCorp Vault options of Camel
         * @return Whether they still select this server
         */
        boolean isSelectedBy(HashicorpVaultConfiguration hashicorp) {
            return host.equals(hashicorp.getHost())
                && Objects.equals(scheme, hashicorp.getScheme())
                && Objects.equals(port, hashicorp.getPort())
                && hashicorp.getNamespace() == null
                && !hashicorp.isCloud();
        }
    }
}
