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
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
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
 * Configures Camel's global HashiCorp Vault options, used by {@code {{hashicorp:...}}} placeholders and the
 * refresh of their secrets, from the Micronaut Vault client configuration ({@code vault.client.uri} and
 * {@code vault.client.token}), when {@code camel-hashicorp-vault} is on the classpath.
 *
 * <p>camel-main binds the {@code camel.vault.hashicorp.*} options only after this listener runs, so
 * the listener cannot see them in the main configuration. It reads them from the sources that camel-main
 * binds them from instead, the Micronaut environment and Camel's properties: when any option that selects
 * the Vault server ({@code host}, {@code port}, {@code scheme}, {@code cloud} or {@code namespace}) is set,
 * Camel talks to a server of its own and the listener copies nothing. It also copies nothing when any of
 * these options is set in code before Camel is configured.</p>
 *
 * <p>Otherwise it selects the server of the Micronaut Vault client. When the camel-main bootstrap is created,
 * before any listener can reach them, the HashiCorp Vault options become ones that give Camel the token of the
 * client only while they select its server, whenever Camel reads it: a server that a listener or an option
 * selects instead keeps the precedence that Camel gives it, and gets no token. Once Camel has the token, it
 * talks to that server, so the options can no longer select another one. A token set for Camel itself takes
 * precedence over the one of the client.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Internal
@Requires(classes = HashicorpVaultComponent.class)
@Requires(property = HashicorpVaultBridge.URI)
final class HashicorpVaultBridge extends MainListenerSupport implements BeanCreatedEventListener<BaseMainSupport> {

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
    public BaseMainSupport onCreated(BeanCreatedEvent<BaseMainSupport> event) {
        install(event.getBean());
        return event.getBean();
    }

    /**
     * Makes the HashiCorp Vault options of camel-main ones that can give Camel the token of the Micronaut Vault
     * client, before any listener can reach them, so that every listener configures the options that Camel uses.
     *
     * @param main The camel-main bootstrap, not initialized yet
     */
    static void install(BaseMainSupport main) {
        VarHandle field = BridgedOptions.FIELD;
        if (field == null) {
            LOG.warn("camel-main does not let the HashiCorp Vault options be replaced: Camel's HashiCorp Vault support does not use the Micronaut Vault client configuration");
            return;
        }
        VaultConfigurationProperties vault = main.configure().vault();
        HashicorpVaultConfigurationProperties current = vault.hashicorp();
        if (current instanceof BridgedOptions) {
            return;
        }
        BridgedOptions options = new BridgedOptions(main.configure());
        options.setToken(current.getToken());
        options.setHost(current.getHost());
        options.setPort(current.getPort());
        options.setScheme(current.getScheme());
        options.setCloud(current.isCloud());
        options.setNamespace(current.getNamespace());
        options.setRefreshEnabled(current.isRefreshEnabled());
        options.setRefreshPeriod(current.getRefreshPeriod());
        options.setSecrets(current.getSecrets());
        field.set(vault, options);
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
        if (!(main.configure().vault().hashicorp() instanceof BridgedOptions hashicorp)) {
            LOG.debug("The HashiCorp Vault options of Camel were not installed: Camel's HashiCorp Vault support does not use the Micronaut Vault client configuration");
            return;
        }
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
        Server server = new Server(host, scheme, port != -1 ? String.valueOf(port) : null);
        hashicorp.setHost(host);
        if (scheme != null) {
            hashicorp.setScheme(scheme);
        }
        if (server.port() != null) {
            hashicorp.setPort(server.port());
        }
        environment.getProperty(TOKEN, String.class).ifPresent(token -> hashicorp.bridge(server, token));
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
     * select its server, unless a token is set for Camel itself.
     *
     * <p>Camel reads the token first, then the options that select the server, and connects to that server with
     * the token. So once the options have given the token, they keep selecting its server: changing the server
     * then fails. The token and these options are read and changed under one lock, so that a change from
     * another thread cannot come between the token and the server it is given for.</p>
     */
    static final class BridgedOptions extends HashicorpVaultConfigurationProperties {

        // the field of camel-main's vault options that holds the HashiCorp Vault options, which it has no setter for
        static final @Nullable VarHandle FIELD = field();

        private final Object lock = new Object();
        private @Nullable Server server;
        private @Nullable String clientToken;
        private boolean given;

        BridgedOptions(MainConfigurationProperties parent) {
            super(parent);
        }

        /**
         * Gives Camel the token of the Micronaut Vault client while these options select its server.
         *
         * @param server The server of the client
         * @param token  The token of the client
         */
        void bridge(Server server, String token) {
            synchronized (lock) {
                this.server = server;
                this.clientToken = token;
            }
        }

        @Override
        public @Nullable String getToken() {
            synchronized (lock) {
                String token = super.getToken();
                if (token != null || clientToken == null || server == null || !server.isSelectedBy(this)) {
                    return token;
                }
                given = true;
                return clientToken;
            }
        }

        @Override
        public void setHost(@Nullable String host) {
            synchronized (lock) {
                checkServerCanChange("host", !Objects.equals(host, super.getHost()));
                super.setHost(host);
            }
        }

        @Override
        public void setPort(@Nullable String port) {
            synchronized (lock) {
                checkServerCanChange("port", !Objects.equals(port, super.getPort()));
                super.setPort(port);
            }
        }

        @Override
        public void setScheme(@Nullable String scheme) {
            synchronized (lock) {
                checkServerCanChange("scheme", !Objects.equals(scheme, super.getScheme()));
                super.setScheme(scheme);
            }
        }

        @Override
        public void setCloud(boolean cloud) {
            synchronized (lock) {
                checkServerCanChange("cloud", cloud != super.isCloud());
                super.setCloud(cloud);
            }
        }

        @Override
        public void setNamespace(@Nullable String namespace) {
            synchronized (lock) {
                checkServerCanChange("namespace", !Objects.equals(namespace, super.getNamespace()));
                super.setNamespace(namespace);
            }
        }

        @Override
        public @Nullable String getHost() {
            synchronized (lock) {
                return super.getHost();
            }
        }

        @Override
        public @Nullable String getPort() {
            synchronized (lock) {
                return super.getPort();
            }
        }

        @Override
        public @Nullable String getScheme() {
            synchronized (lock) {
                return super.getScheme();
            }
        }

        @Override
        public boolean isCloud() {
            synchronized (lock) {
                return super.isCloud();
            }
        }

        @Override
        public @Nullable String getNamespace() {
            synchronized (lock) {
                return super.getNamespace();
            }
        }

        private void checkServerCanChange(String option, boolean changes) {
            if (given && changes) {
                throw new IllegalStateException("Camel's HashiCorp Vault support already uses the token of the Micronaut Vault client for "
                    + server + ": " + CAMEL_PREFIX + option + " can no longer select another server");
            }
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
