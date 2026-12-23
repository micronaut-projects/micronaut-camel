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
import java.util.HashSet;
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
        Properties sslProperties = ssl == null ? null : applySslProperties(name, configuration, ssl.properties());
        Properties sslDefaults = new Properties();
        if (sslProperties != null) {
            sslDefaults.putAll(sslProperties);
        }
        boolean hostnameVerifier = ssl != null && applyHostnameVerifier(name, configuration, ssl.hostnameVerifier());
        applied.put(component, new Applied(serverUri, userName, password, socketFactory, sslProperties, sslDefaults, hostnameVerifier));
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
     * @return The SSL properties that the component is given, or {@code null} when it keeps its own: a copy of those
     * of the Micronaut MQTT client, as the endpoints share the component's, and Camel adds the entries an endpoint
     * sets to them
     */
    private @Nullable Properties applySslProperties(String name, PahoMqtt5Configuration configuration, @Nullable Properties properties) {
        if (properties == null || configuration.getSslClientProps() != null
            || CamelComponentOptions.isSet(environment, name, SSL_CLIENT_PROPS)) {
            return null;
        }
        Properties sslProperties = new Properties();
        sslProperties.putAll(properties);
        configuration.setSslClientProps(sslProperties);
        return sslProperties;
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
     * Keeps the SSL properties that the component shares with its endpoints to the settings of Micronaut's
     * server, and removes the credentials and SSL settings of Micronaut's server, which an endpoint has from
     * its component, from an endpoint that connects to another server.
     */
    private Endpoint isolate(String uri, Endpoint endpoint) {
        if (endpoint instanceof PahoMqtt5Endpoint mqttEndpoint
            && mqttEndpoint.getComponent() instanceof PahoMqtt5Component component) {
            Applied settings = applied.get(component);
            if (settings != null) {
                PahoMqtt5Configuration configuration = mqttEndpoint.getConfiguration();
                Set<String> query = query(uri);
                boolean elsewhere = connectsElsewhere(component, configuration, mqttEndpoint, settings.brokerUrl());
                if (settings.sslProperties() != null) {
                    separateSslEntries(configuration, settings, query, elsewhere);
                }
                if (elsewhere) {
                    removeServerSettings(configuration, settings, query.stream().map(PahoMqtt5ComponentCustomizer::normalize).collect(Collectors.toSet()));
                }
            }
        }
        return endpoint;
    }

    /**
     * An endpoint shares the SSL properties of its component, and Camel adds the entries that the endpoint
     * sets, as {@code sslClientProps[<key>]}, to them: the endpoint gets properties of its own, without the
     * settings of Micronaut's server when it connects to another server, and the component's are restored.
     */
    private static void separateSslEntries(PahoMqtt5Configuration configuration, Applied settings, Set<String> query, boolean elsewhere) {
        Properties shared = settings.sslProperties();
        Set<String> entries = sslEntries(query);
        if (shared == null || configuration.getSslClientProps() != shared || entries.isEmpty()) {
            return;
        }
        Properties own = new Properties();
        synchronized (shared) {
            if (!elsewhere) {
                own.putAll(settings.sslDefaults());
            }
            for (String entry : entries) {
                Object value = shared.get(entry);
                if (value != null) {
                    own.put(entry, value);
                }
            }
            shared.clear();
            shared.putAll(settings.sslDefaults());
        }
        configuration.setSslClientProps(own);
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
        if (settings.sslProperties() != null && !sets(options, SSL_CLIENT_PROPS)) {
            configuration.setSslClientProps(null);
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
     * @return The names of the options of an endpoint URI
     */
    private static Set<String> query(String uri) {
        try {
            return URISupport.parseQuery(URISupport.extractQuery(uri)).keySet();
        } catch (URISyntaxException _) {
            return Set.of();
        }
    }

    /**
     * @param query The names of the options of an endpoint URI
     * @return The keys of the SSL properties that the endpoint sets one by one, as {@code sslClientProps.<key>}
     * or {@code sslClientProps[<key>]}
     */
    private static Set<String> sslEntries(Set<String> query) {
        Set<String> entries = new HashSet<>();
        for (String name : query) {
            int separator = indexOfAny(name, '.', '[');
            if (separator > 0 && normalize(name.substring(0, separator)).equals(normalize(SSL_CLIENT_PROPS))) {
                String entry = name.substring(separator + 1);
                entries.add(name.charAt(separator) == '[' && entry.endsWith("]") ? entry.substring(0, entry.length() - 1) : entry);
            }
        }
        return entries;
    }

    private static int indexOfAny(String name, char first, char second) {
        int a = name.indexOf(first);
        int b = name.indexOf(second);
        return a < 0 || (b >= 0 && b < a) ? b : a;
    }

    /**
     * @param options The options of an endpoint URI, in lower case and without dashes, as Camel matches them
     * @param option  An option, in camel case
     * @return Whether the endpoint sets the option, or an entry of it, as {@code sslClientProps.<key>} or {@code sslClientProps[<key>]}
     */
    private static boolean sets(Set<String> options, String option) {
        String normalized = normalize(option);
        return options.stream().anyMatch(name -> name.equals(normalized) || name.startsWith(normalized + '.') || name.startsWith(normalized + '['));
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
     * @param sslProperties    The SSL properties it set, which the endpoints share
     * @param sslDefaults      The SSL properties of Micronaut MQTT
     * @param hostnameVerifier Whether it set the host name verifier
     */
    private record Applied(String brokerUrl, boolean userName, boolean password,
                           boolean socketFactory, @Nullable Properties sslProperties, Properties sslDefaults,
                           boolean hostnameVerifier) {
    }
}
