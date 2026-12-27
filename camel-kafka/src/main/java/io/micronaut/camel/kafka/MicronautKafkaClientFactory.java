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

import io.micronaut.configuration.kafka.config.KafkaDefaultConfiguration;
import org.apache.camel.component.kafka.DefaultKafkaClientFactory;
import org.apache.camel.component.kafka.KafkaClientFactory;
import org.apache.camel.component.kafka.KafkaConfiguration;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.common.config.SaslConfigs;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The Camel {@link KafkaClientFactory} of a Kafka component that connects to the brokers of Micronaut
 * Kafka. It adds the common client properties of Micronaut Kafka ({@code kafka.*}, such as
 * {@code security.protocol}, {@code sasl.*} and {@code ssl.*}) to the configuration of the Kafka
 * producers and consumers Camel creates.
 *
 * <p>The properties describe how to connect to Micronaut's cluster, so they are only added to a
 * client whose {@code bootstrap.servers} are the {@code kafka.bootstrap.servers} of Micronaut Kafka:
 * an endpoint that sets other {@code brokers} gets none of them.</p>
 *
 * <p>Camel options take precedence: a Micronaut property is added where Camel leaves the client
 * property unset. The security properties, {@code security.protocol}, {@code sasl.*} and
 * {@code ssl.*}, also replace the value Camel uses by default, unless the corresponding Camel option
 * is set, on the component or on the endpoint, even to that same value. The properties of Micronaut's
 * own consumers and producers ({@code kafka.consumers.*} and {@code kafka.producers.*}) are not
 * used.</p>
 *
 * <p>{@link KafkaComponentCustomizer} gives a factory to each Kafka component whose brokers it sets
 * from Micronaut Kafka.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public final class MicronautKafkaClientFactory extends DefaultKafkaClientFactory {

    /**
     * The Camel options whose name is not the client property in camel case.
     */
    private static final Map<String, String> CAMEL_OPTIONS = Map.of(
        "ssl.endpoint.identification.algorithm", "sslEndpointAlgorithm",
        "sasl.kerberos.kinit.cmd", "kerberosInitCmd",
        "sasl.kerberos.min.time.before.relogin", "kerberosBeforeReloginMinTime",
        "sasl.kerberos.ticket.renew.jitter", "kerberosRenewJitter",
        "sasl.kerberos.ticket.renew.window.factor", "kerberosRenewWindowFactor",
        "sasl.kerberos.principal.to.local.rules", "kerberosPrincipalToLocalRules"
    );
    private static final String ADDITIONAL_PROPERTIES = "additionalProperties.";
    /**
     * The client properties that Camel derives from the {@code saslAuthType} option.
     */
    private static final Set<String> SASL_AUTH_TYPE_PROPERTIES = Set.of(
        CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, SaslConfigs.SASL_MECHANISM, SaslConfigs.SASL_JAAS_CONFIG);
    private static final String SASL_AUTH_TYPE = "saslAuthType";

    private final Set<String> bootstrapServers;
    private final Properties clientProperties;
    private final Set<String> setByCamel;
    private final KafkaConfiguration componentConfiguration;
    private final Properties producerDefaults;
    private final Properties consumerDefaults;

    /**
     * @param bootstrapServers       The bootstrap servers of Micronaut Kafka
     * @param clientProperties       The client properties of Micronaut Kafka
     * @param setByCamel             The client properties whose Camel option is set
     * @param componentConfiguration The configuration of the component, whose additional properties and
     *                               authentication type are read when a client is created, once Camel has set them
     */
    MicronautKafkaClientFactory(String bootstrapServers, Properties clientProperties, Set<String> setByCamel,
                                KafkaConfiguration componentConfiguration) {
        this.bootstrapServers = servers(bootstrapServers);
        this.clientProperties = clientProperties;
        this.setByCamel = Set.copyOf(setByCamel);
        this.componentConfiguration = componentConfiguration;
        KafkaConfiguration defaults = new KafkaConfiguration();
        this.producerDefaults = defaults.createProducerProperties();
        this.consumerDefaults = defaults.createConsumerProperties();
    }

    @Override
    public Producer getProducer(Properties kafkaProps) {
        return super.getProducer(merge(kafkaProps, producerDefaults));
    }

    @Override
    public Consumer getConsumer(Properties kafkaProps) {
        return super.getConsumer(merge(kafkaProps, consumerDefaults));
    }

    /**
     * @return The client properties of Micronaut Kafka that are added to Camel's clients
     */
    public Properties getClientProperties() {
        Properties copy = new Properties();
        copy.putAll(clientProperties);
        return copy;
    }

    /**
     * @param options The options of an endpoint, such as {@code securityProtocol}
     * @return The factory of the endpoint, which also leaves the client properties of these options
     */
    MicronautKafkaClientFactory withEndpointOptions(Collection<String> options) {
        Set<String> normalized = options.stream().map(MicronautKafkaClientFactory::normalize).collect(Collectors.toSet());
        Set<String> set = new HashSet<>(setByCamel);
        if (normalized.contains(normalize(SASL_AUTH_TYPE))) {
            set.addAll(SASL_AUTH_TYPE_PROPERTIES);
        }
        for (String key : clientProperties.stringPropertyNames()) {
            if (options.contains(ADDITIONAL_PROPERTIES + key)
                || Arrays.stream(camelOptions(key)).map(MicronautKafkaClientFactory::normalize).anyMatch(normalized::contains)) {
                set.add(key);
            }
        }
        return set.equals(setByCamel) ? this : new MicronautKafkaClientFactory(String.join(",", bootstrapServers), clientProperties, set, componentConfiguration);
    }

    /**
     * Adds the client properties of Micronaut Kafka to the properties of a Camel client.
     *
     * @param camelProperties The properties of the client, from the Camel options
     * @param camelDefaults   The properties Camel uses when no option is set
     * @return The merged properties
     */
    Properties merge(Properties camelProperties, Properties camelDefaults) {
        Properties merged = new Properties();
        merged.putAll(camelProperties);
        if (!bootstrapServers.equals(servers(camelProperties.get(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG)))) {
            // another cluster, whose security settings are not Micronaut's
            return merged;
        }
        for (Map.Entry<Object, Object> entry : clientProperties.entrySet()) {
            String key = entry.getKey().toString();
            Object camelValue = camelProperties.get(key);
            if (camelValue == null || replacesDefault(key, camelValue, camelDefaults)) {
                merged.put(key, entry.getValue());
            }
        }
        return merged;
    }

    /**
     * @param key A Kafka client property, such as {@code security.protocol}
     * @return The names of the Camel options that set it, such as {@code securityProtocol}
     */
    static String[] camelOptions(String key) {
        String[] words = key.split("\\.");
        StringBuilder option = new StringBuilder(words[0]);
        for (int i = 1; i < words.length; i++) {
            if (!words[i].isEmpty()) {
                option.append(Character.toUpperCase(words[i].charAt(0))).append(words[i].substring(1));
            }
        }
        String alias = CAMEL_OPTIONS.get(key);
        return alias == null ? new String[] {option.toString()} : new String[] {option.toString(), alias};
    }

    /**
     * @param configuration The default configuration of Micronaut Kafka
     * @return Its Kafka client properties
     */
    static Properties clientProperties(KafkaDefaultConfiguration configuration) {
        Properties properties = new Properties();
        configuration.getConfig().forEach((key, value) -> {
            if (isClientProperty(key.toString())) {
                properties.put(key, value);
            }
        });
        return properties;
    }

    private boolean replacesDefault(String key, Object camelValue, Properties camelDefaults) {
        return isSecurityProperty(key)
            && !isSetByCamel(key)
            && Objects.equals(String.valueOf(camelValue), String.valueOf(camelDefaults.get(key)));
    }

    /**
     * @return Whether a Camel option of the component or of the endpoint sets the client property: an option of
     * its own, an entry of the additional properties of the component, however they are set, or the
     * authentication type, from which Camel derives the security protocol, the SASL mechanism and the JAAS
     * configuration
     */
    private boolean isSetByCamel(String key) {
        if (setByCamel.contains(key)) {
            return true;
        }
        Map<String, Object> additionalProperties = componentConfiguration.getAdditionalProperties();
        if (additionalProperties != null && additionalProperties.containsKey(key)) {
            return true;
        }
        return componentConfiguration.getSaslAuthType() != null && SASL_AUTH_TYPE_PROPERTIES.contains(key);
    }

    private static boolean isSecurityProperty(String key) {
        return key.equals(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG) || key.startsWith("sasl.") || key.startsWith("ssl.");
    }

    private static boolean isClientProperty(String key) {
        // Kafka client properties are lower case words separated by dots, whereas the settings of
        // Micronaut Kafka itself, such as health-timeout, are hyphenated or start with a known prefix
        return key.indexOf('-') < 0
            && !key.equals("enabled")
            && !key.startsWith("health.")
            && !key.startsWith("topics");
    }

    private static Set<String> servers(@Nullable Object servers) {
        if (servers == null) {
            return Set.of();
        }
        return Arrays.stream(servers.toString().split(","))
            .map(String::trim)
            .filter(server -> !server.isEmpty())
            .map(server -> server.toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
    }

    private static String normalize(String option) {
        return option.replace("-", "").toLowerCase(Locale.ROOT);
    }
}
