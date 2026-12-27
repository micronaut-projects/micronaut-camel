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
package io.micronaut.camel.mqtt;

import io.micronaut.camel.properties.CamelComponentOptions;
import io.micronaut.camel.requires.RequiresCamelPahoMqtt5;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.core.util.StringUtils;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.Component;
import org.apache.camel.Endpoint;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Component;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Configuration;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Constants;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Endpoint;
import org.apache.camel.spi.ComponentCustomizer;
import org.apache.camel.util.URISupport;
import org.jspecify.annotations.Nullable;

import javax.net.SocketFactory;
import javax.net.ssl.HostnameVerifier;
import java.net.URISyntaxException;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.stream.Collectors;

/**
 * Connects the Camel Paho MQTT 5 (camel-paho-mqtt5) components to the server of Micronaut MQTT: a
 * component that has neither a broker of its own ({@code brokerUrl} other than Camel's default,
 * {@code serverURIs}) nor a {@code client} gets {@code mqtt.client.server-uri} as {@code brokerUrl},
 * and then, as they belong to that server, the credentials {@code mqtt.client.user-name} and
 * {@code mqtt.client.password} and the SSL settings of the Micronaut MQTT client, where the component
 * does not set them. An option set with {@code camel.component.<name>.*} is left unchanged.
 *
 * <p>An endpoint of such a component that connects elsewhere, with its own {@code brokerUrl},
 * {@code serverURIs} or {@code client}, does not inherit the credentials and SSL settings of Micronaut's
 * server. The client id is not shared, as an MQTT server accepts one connection per client id.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@RequiresCamelPahoMqtt5
@Requires(classes = PahoMqtt5Component.class)
@Requires(property = MqttClientSettings.SERVER_URI)
@Requires(property = MqttClientSettings.ENABLED, notEquals = StringUtils.FALSE)
final class PahoMqtt5ComponentCustomizer implements ComponentCustomizer {

    private static final String SSL_CLIENT_PROPS = "sslClientProps";

    private final Environment environment;
    private final @Nullable MqttSslSettings sslSettings;
    private final Map<Component, Applied> applied = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<CamelContext> contexts = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    /**
     * @param environment The environment
     * @param sslSettings The SSL settings of the Micronaut MQTT client, when it is on the classpath
     */
    PahoMqtt5ComponentCustomizer(Environment environment, @Nullable MqttSslSettings sslSettings) {
        this.environment = environment;
        this.sslSettings = sslSettings;
    }

    @Override
    public boolean isEnabled(String name, Component target) {
        return target instanceof PahoMqtt5Component;
    }

    @Override
    public void configure(String name, Component target) {
        PahoMqtt5Component component = (PahoMqtt5Component) target;
        PahoMqtt5Configuration configuration = component.getConfiguration();
        String serverUri = environment.getProperty(MqttClientSettings.SERVER_URI, String.class).orElse(null);
        if (serverUri == null || configuration == null || connectsElsewhere(component, configuration, PahoMqtt5Constants.DEFAULT_BROKER_URL)
            || CamelComponentOptions.isSet(environment, name, "brokerUrl", "serverURIs", "client")) {
            return;
        }
        configuration.setBrokerUrl(serverUri);
        boolean userName = configuration.getUserName() == null && !CamelComponentOptions.isSet(environment, name, "userName")
            && MqttClientSettings.apply(environment, "mqtt.client.user-name", configuration::setUserName);
        boolean password = configuration.getPassword() == null && !CamelComponentOptions.isSet(environment, name, "password")
            && MqttClientSettings.apply(environment, "mqtt.client.password", configuration::setPassword);
        MqttSslSettings.Ssl ssl = sslSettings == null ? null : sslSettings.get();
        boolean socketFactory = ssl != null && applySocketFactory(name, configuration, ssl.socketFactory());
        Properties sslProperties = ssl == null ? null : sslProperties(name, configuration, ssl.properties());
        boolean hostnameVerifier = ssl != null && applyHostnameVerifier(name, configuration, ssl.hostnameVerifier());
        applied.put(component, new Applied(serverUri, userName, password, socketFactory, sslProperties, hostnameVerifier));
        CamelContext camelContext = component.getCamelContext();
        if (camelContext != null && contexts.add(camelContext)) {
            camelContext.getCamelContextExtension().registerEndpointCallback(this::isolate);
        }
    }

    /**
     * @return Whether the component is given the socket factory of the Micronaut MQTT client
     */
    private boolean applySocketFactory(String name, PahoMqtt5Configuration configuration, @Nullable SocketFactory socketFactory) {
        if (socketFactory == null || configuration.getSocketFactory() != null
            || CamelComponentOptions.isSet(environment, name, "socketFactory")) {
            return false;
        }
        configuration.setSocketFactory(socketFactory);
        return true;
    }

    /**
     * The component is not given the SSL properties: its endpoints would share them, and Camel adds the entries
     * that an endpoint sets to them. Each endpoint gets a copy instead, once Camel has created it.
     *
     * @return The SSL properties for the endpoints that connect to Micronaut's server, or {@code null} when the
     * component has its own
     */
    private @Nullable Properties sslProperties(String name, PahoMqtt5Configuration configuration, @Nullable Properties properties) {
        if (properties == null || configuration.getSslClientProps() != null
            || CamelComponentOptions.isSet(environment, name, SSL_CLIENT_PROPS)) {
            return null;
        }
        return copy(properties);
    }

    /**
     * @return A copy of the properties, with those they inherit from their defaults, which {@link Properties#putAll} leaves out
     */
    private static Properties copy(Properties properties) {
        Properties copy = new Properties();
        copy.putAll(properties);
        for (String key : properties.stringPropertyNames()) {
            copy.setProperty(key, properties.getProperty(key));
        }
        return copy;
    }

    /**
     * @return Whether the component is given the host name verifier of the Micronaut MQTT client
     */
    private boolean applyHostnameVerifier(String name, PahoMqtt5Configuration configuration, @Nullable HostnameVerifier hostnameVerifier) {
        if (hostnameVerifier == null || configuration.getSslHostnameVerifier() != null
            || CamelComponentOptions.isSet(environment, name, "sslHostnameVerifier")) {
            return false;
        }
        configuration.setSslHostnameVerifier(hostnameVerifier);
        return true;
    }

    /**
     * Gives an endpoint that connects to Micronaut's server SSL properties of its own, and removes the
     * credentials and SSL settings of Micronaut's server, which an endpoint has from its component, from an
     * endpoint that connects to another server.
     */
    private Endpoint isolate(String uri, Endpoint endpoint) {
        if (endpoint instanceof PahoMqtt5Endpoint mqttEndpoint
            && mqttEndpoint.getComponent() instanceof PahoMqtt5Component component) {
            Applied settings = applied.get(component);
            if (settings != null) {
                PahoMqtt5Configuration configuration = mqttEndpoint.getConfiguration();
                Set<String> options = options(uri);
                if (connectsElsewhere(component, configuration, mqttEndpoint, settings.brokerUrl())) {
                    removeServerSettings(configuration, settings, options);
                } else {
                    addSslProperties(component, configuration, settings, options);
                }
            }
        }
        return endpoint;
    }

    /**
     * Adds the SSL properties of Micronaut's server to those that the endpoint sets one by one, as
     * {@code sslClientProps[<key>]}, which take precedence. Properties that the component or the endpoint sets
     * as a whole are left unchanged.
     */
    private static void addSslProperties(PahoMqtt5Component component, PahoMqtt5Configuration configuration, Applied settings, Set<String> options) {
        Properties micronauts = settings.sslProperties();
        Properties own = configuration.getSslClientProps();
        if (micronauts == null || component.getConfiguration().getSslClientProps() != null
            || (own != null && !setsEntries(options, SSL_CLIENT_PROPS))) {
            return;
        }
        Properties sslProperties = copy(micronauts);
        if (own != null) {
            sslProperties.putAll(own);
        }
        configuration.setSslClientProps(sslProperties);
    }

    private static void removeServerSettings(PahoMqtt5Configuration configuration, Applied settings, Set<String> options) {
        if (settings.userName() && !sets(options, "userName")) {
            configuration.setUserName(null);
        }
        if (settings.password() && !sets(options, "password")) {
            configuration.setPassword(null);
        }
        if (settings.socketFactory() && !sets(options, "socketFactory")) {
            configuration.setSocketFactory(null);
        }
        if (settings.hostnameVerifier() && !sets(options, "sslHostnameVerifier")) {
            configuration.setSslHostnameVerifier(null);
        }
    }

    private static boolean connectsElsewhere(PahoMqtt5Component component, PahoMqtt5Configuration configuration, String brokerUrl) {
        return component.getClient() != null
            || configuration.getServerURIs() != null
            || (configuration.getBrokerUrl() != null && !configuration.getBrokerUrl().equals(brokerUrl));
    }

    private static boolean connectsElsewhere(PahoMqtt5Component component, PahoMqtt5Configuration configuration,
                                             PahoMqtt5Endpoint endpoint, String brokerUrl) {
        return (endpoint.getClient() != null && endpoint.getClient() != component.getClient())
            || connectsElsewhere(component, configuration, brokerUrl);
    }

    /**
     * @return The names of the options of an endpoint URI, in lower case and without dashes, as Camel matches them
     */
    private static Set<String> options(String uri) {
        try {
            return URISupport.parseQuery(URISupport.extractQuery(uri)).keySet().stream()
                .map(PahoMqtt5ComponentCustomizer::normalize)
                .collect(Collectors.toSet());
        } catch (URISyntaxException _) {
            return Set.of();
        }
    }

    /**
     * @param options The options of an endpoint URI, as {@link #options(String)} returns them
     * @param option  An option, in camel case
     * @return Whether the endpoint sets the option
     */
    private static boolean sets(Set<String> options, String option) {
        return options.contains(normalize(option));
    }

    /**
     * @param options The options of an endpoint URI, as {@link #options(String)} returns them
     * @param option  A map option, in camel case
     * @return Whether the endpoint only sets entries of the option, as {@code sslClientProps.<key>} or
     * {@code sslClientProps[<key>]}, rather than the option itself
     */
    private static boolean setsEntries(Set<String> options, String option) {
        String normalized = normalize(option);
        return !options.contains(normalized)
            && options.stream().anyMatch(name -> name.startsWith(normalized + '.') || name.startsWith(normalized + '['));
    }

    private static String normalize(String option) {
        return option.replace("-", "").toLowerCase(Locale.ROOT);
    }

    /**
     * What this customizer set on a component.
     *
     * @param brokerUrl        The URL of Micronaut's server
     * @param userName         Whether it set the user name
     * @param password         Whether it set the password
     * @param socketFactory    Whether it set the socket factory
     * @param sslProperties    The SSL properties of Micronaut MQTT, which its endpoints get a copy of
     * @param hostnameVerifier Whether it set the host name verifier
     */
    private record Applied(String brokerUrl, boolean userName, boolean password,
                           boolean socketFactory, @Nullable Properties sslProperties,
                           boolean hostnameVerifier) {
    }
}
