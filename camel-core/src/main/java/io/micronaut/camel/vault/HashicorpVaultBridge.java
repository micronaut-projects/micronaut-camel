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
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * Configures Camel's HashiCorp Vault support, used by {@code {{hashicorp:...}}} placeholders and the
 * {@code hashicorp-vault} component, from the Micronaut Vault client configuration
 * ({@code vault.client.uri} and {@code vault.client.token}), when {@code camel-hashicorp-vault} is on the classpath.
 *
 * <p>camel-main binds the {@code camel.vault.hashicorp.*} options only after this listener runs, so
 * the listener cannot see them in the main configuration. It reads them from the environment instead:
 * when any option that selects the Vault server ({@code host}, {@code port}, {@code scheme},
 * {@code cloud} or {@code namespace}) is set, Camel talks to a server of its own and the listener
 * copies nothing, so that the token of the Micronaut Vault client is never sent to another server. It
 * also copies nothing when any of these options is set in code.</p>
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
        for (String option : CONNECTION_OPTIONS) {
            if (environment.containsProperty(CAMEL_PREFIX + option)) {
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
        hashicorp.setHost(host);
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : null;
        if (scheme != null) {
            hashicorp.setScheme(scheme);
        }
        int port = port(uri.getPort(), scheme);
        if (port != -1) {
            hashicorp.setPort(String.valueOf(port));
        }
        if (hashicorp.getToken() == null) {
            environment.getProperty(TOKEN, String.class).ifPresent(hashicorp::setToken);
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
}
