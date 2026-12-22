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
package io.micronaut.camel.nats;

import io.micronaut.camel.BeanProviders;
import io.micronaut.camel.properties.CamelComponentOptions;
import io.micronaut.camel.requires.RequiresCamelNats;
import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.core.util.StringUtils;
import io.nats.client.Connection;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.Component;
import org.apache.camel.Endpoint;
import org.apache.camel.component.nats.NatsComponent;
import org.apache.camel.component.nats.NatsConfiguration;
import org.apache.camel.component.nats.NatsEndpoint;
import org.apache.camel.spi.ComponentCustomizer;
import org.apache.camel.util.URISupport;

import java.net.URISyntaxException;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.stream.Collectors;

/**
 * Gives the Camel NATS component the NATS {@link Connection} bean, such as the connection of Micronaut
 * NATS ({@code nats.*}), unless {@code camel.component.nats.connection} or
 * {@code camel.component.nats.servers} is set. When there are several connections, the primary one
 * is used. Camel does not close a connection it is given.
 *
 * <p>Endpoints then use that connection, except an endpoint that sets {@code servers} without a
 * {@code connection}, which connects to its servers.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@RequiresCamelNats
@Requires(classes = {NatsComponent.class, Connection.class})
@Requires(beans = Connection.class)
@Requires(property = NatsComponentCustomizer.ENABLED, notEquals = StringUtils.FALSE)
final class NatsComponentCustomizer implements ComponentCustomizer {

    /**
     * The property that disables the integration with Micronaut NATS when {@code false}.
     */
    static final String ENABLED = "micronaut.camel.nats.enabled";

    private final BeanContext beanContext;
    private final Environment environment;
    private final Map<Component, Connection> given = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<CamelContext> contexts = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    /**
     * @param beanContext The bean context, which has the NATS connections
     * @param environment The environment
     */
    NatsComponentCustomizer(BeanContext beanContext, Environment environment) {
        this.beanContext = beanContext;
        this.environment = environment;
    }

    @Override
    public boolean isEnabled(String name, Component target) {
        return target instanceof NatsComponent;
    }

    @Override
    public void configure(String name, Component target) {
        NatsComponent component = (NatsComponent) target;
        NatsConfiguration configuration = component.getConfiguration();
        if (configuration.getConnection() == null && configuration.getServers() == null
            && !CamelComponentOptions.isSet(environment, name, "connection", "servers")) {
            // with several connections and none primary, the routes choose
            BeanProviders.findSingle(beanContext, Connection.class).ifPresent(connection -> {
                configuration.setConnection(connection);
                given.put(component, connection);
                CamelContext camelContext = component.getCamelContext();
                if (camelContext != null && contexts.add(camelContext)) {
                    camelContext.getCamelContextExtension().registerEndpointCallback(this::isolate);
                }
            });
        }
    }

    /**
     * Removes the connection that an endpoint has from its component, when the endpoint sets {@code servers}
     * without a {@code connection}, so that the endpoint connects to its servers.
     */
    private Endpoint isolate(String uri, Endpoint endpoint) {
        if (endpoint instanceof NatsEndpoint natsEndpoint
            && natsEndpoint.getComponent() instanceof NatsComponent component) {
            Connection connection = given.get(component);
            NatsConfiguration configuration = natsEndpoint.getConfiguration();
            if (connection != null && configuration.getConnection() == connection) {
                Set<String> options = options(uri);
                if (options.contains("servers") && !options.contains("connection")) {
                    configuration.setConnection(null);
                }
            }
        }
        return endpoint;
    }

    /**
     * @return The options of an endpoint URI, in lower case and without dashes, as Camel matches them
     */
    private static Set<String> options(String uri) {
        try {
            return URISupport.parseQuery(URISupport.extractQuery(uri)).keySet().stream()
                .map(option -> option.replace("-", "").toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        } catch (URISyntaxException _) {
            return Set.of();
        }
    }
}
