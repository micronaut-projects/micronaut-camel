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
package io.micronaut.camel.kafka;

import io.micronaut.camel.properties.CamelComponentOptions;
import io.micronaut.camel.requires.RequiresCamelKafka;
import io.micronaut.configuration.kafka.config.KafkaDefaultConfiguration;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.core.util.StringUtils;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.Component;
import org.apache.camel.Endpoint;
import org.apache.camel.component.kafka.KafkaClientFactory;
import org.apache.camel.component.kafka.KafkaComponent;
import org.apache.camel.component.kafka.KafkaConfiguration;
import org.apache.camel.component.kafka.KafkaEndpoint;
import org.apache.camel.spi.ComponentCustomizer;
import org.apache.camel.util.URISupport;
import org.apache.kafka.clients.CommonClientConfigs;
import org.jspecify.annotations.Nullable;

import java.net.URISyntaxException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.stream.Collectors;

/**
 * Connects the Camel Kafka components to the brokers of Micronaut Kafka: a component whose
 * {@code brokers} are not set, with {@code camel.component.<name>.brokers} or otherwise, gets the
 * {@code kafka.bootstrap.servers} of Micronaut Kafka, and a {@link MicronautKafkaClientFactory} that
 * adds the common client properties of Micronaut Kafka, such as its security settings, to the clients
 * that connect to those brokers.
 *
 * <p>The factory is not set when the component's {@code kafkaClientFactory} option is set or when the
 * application defines a {@link KafkaClientFactory} bean, which Camel autowires instead. A component
 * with brokers of its own, such as a second component declared with {@code camel.beans.*}, keeps its
 * own settings.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@RequiresCamelKafka
@Requires(classes = {KafkaComponent.class, KafkaDefaultConfiguration.class})
@Requires(beans = KafkaDefaultConfiguration.class)
@Requires(property = KafkaComponentCustomizer.ENABLED, notEquals = StringUtils.FALSE)
final class KafkaComponentCustomizer implements ComponentCustomizer {

    /**
     * The property that disables the integration with Micronaut Kafka when {@code false}.
     */
    static final String ENABLED = "micronaut.camel.kafka.enabled";

    private final KafkaDefaultConfiguration kafkaConfiguration;
    private final Environment environment;
    private final Set<CamelContext> contexts = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    /**
     * @param kafkaConfiguration The default configuration of Micronaut Kafka
     * @param environment        The environment
     */
    KafkaComponentCustomizer(KafkaDefaultConfiguration kafkaConfiguration, Environment environment) {
        this.kafkaConfiguration = kafkaConfiguration;
        this.environment = environment;
    }

    @Override
    public boolean isEnabled(String name, Component target) {
        return target instanceof KafkaComponent;
    }

    @Override
    public void configure(String name, Component target) {
        KafkaComponent component = (KafkaComponent) target;
        KafkaConfiguration configuration = component.getConfiguration();
        if (configuration.getBrokers() != null || CamelComponentOptions.isSet(environment, name, "brokers")) {
            return;
        }
        String servers = bootstrapServers();
        if (StringUtils.isEmpty(servers)) {
            return;
        }
        configuration.setBrokers(servers);
        CamelContext camelContext = component.getCamelContext();
        if (component.getKafkaClientFactory() == null
            && !CamelComponentOptions.isSet(environment, name, "kafkaClientFactory")
            && (camelContext == null || camelContext.getRegistry().findByType(KafkaClientFactory.class).isEmpty())) {
            Properties clientProperties = MicronautKafkaClientFactory.clientProperties(kafkaConfiguration);
            component.setKafkaClientFactory(new MicronautKafkaClientFactory(servers, clientProperties, setByCamel(name, clientProperties)));
            if (camelContext != null && contexts.add(camelContext)) {
                camelContext.getCamelContextExtension().registerEndpointCallback(KafkaComponentCustomizer::endpointFactory);
            }
        }
    }

    private @Nullable String bootstrapServers() {
        Object servers = kafkaConfiguration.getConfig().get(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG);
        if (servers instanceof Collection<?> list) {
            return list.stream().map(String::valueOf).collect(Collectors.joining(","));
        }
        return servers == null ? null : servers.toString();
    }

    /**
     * @param component        The name of the component
     * @param clientProperties The client properties of Micronaut Kafka
     * @return The client properties whose Camel option is set with {@code camel.component.<name>.*}
     */
    private Set<String> setByCamel(String component, Properties clientProperties) {
        Set<String> set = new HashSet<>();
        String additional = "camel.component." + component + ".additional-properties";
        for (String key : clientProperties.stringPropertyNames()) {
            if (CamelComponentOptions.isSet(environment, component, MicronautKafkaClientFactory.camelOptions(key))
                || environment.containsProperty(additional + '.' + key)
                || environment.containsProperty(additional + '[' + key + ']')) {
                set.add(key);
            }
        }
        return set;
    }

    /**
     * Gives an endpoint of a component configured by this customizer a factory that also leaves the
     * client properties of the endpoint's own options to Camel.
     */
    private static Endpoint endpointFactory(String uri, Endpoint endpoint) {
        if (endpoint instanceof KafkaEndpoint kafkaEndpoint
            && kafkaEndpoint.getComponent().getKafkaClientFactory() instanceof MicronautKafkaClientFactory factory
            && (kafkaEndpoint.getKafkaClientFactory() == null || kafkaEndpoint.getKafkaClientFactory() == factory)) {
            try {
                Set<String> options = URISupport.parseQuery(URISupport.extractQuery(uri)).keySet();
                if (!options.isEmpty()) {
                    kafkaEndpoint.setKafkaClientFactory(factory.withEndpointOptions(options));
                }
            } catch (URISyntaxException e) {
                // Camel has parsed the options of the endpoint already
            }
        }
        return endpoint;
    }
}
