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
package io.micronaut.camel.properties;

import io.micronaut.context.env.PropertySource;
import io.micronaut.context.env.PropertySourcePropertyResolver;
import io.micronaut.core.value.PropertyResolver;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CamelComponentOptionsTest {

    @Test
    void optionsOfTheComponentAreSet() {
        PropertyResolver resolver = resolver(Map.of(
            "camel.component.kafka.brokers", "camel:9092",
            "camel.component.paho-mqtt5.broker-url", "tcp://other:1883"));
        assertTrue(CamelComponentOptions.isSet(resolver, "kafka", "brokers"));
        assertTrue(CamelComponentOptions.isSet(resolver, "paho-mqtt5", "brokerUrl"));
        assertFalse(CamelComponentOptions.isSet(resolver, "kafka", "securityProtocol"));
        assertFalse(CamelComponentOptions.isSet(resolver, "nats", "servers"));
    }

    @Test
    void optionsOfTheConfigurationObjectAreSet() {
        PropertyResolver resolver = resolver(Map.of(
            "camel.component.kafka.configuration.brokers", "camel:9092",
            "camel.component.paho-mqtt5.configuration.userName", "camel"));
        assertTrue(CamelComponentOptions.isSet(resolver, "kafka", "brokers"));
        assertTrue(CamelComponentOptions.isSet(resolver, "paho-mqtt5", "userName"));
        // another option of the configuration object leaves the others unset
        assertFalse(CamelComponentOptions.isSet(resolver, "kafka", "securityProtocol"));
        assertFalse(CamelComponentOptions.isSet(resolver, "paho-mqtt5", "password"));
    }

    @Test
    void nestedOptionsOfTheConfigurationObjectDoNotReplaceIt() {
        // as in YAML, where the options of the configuration object are a map under configuration
        PropertyResolver resolver = resolver(Map.of("camel", Map.of("component", Map.of("kafka",
            Map.of("configuration", Map.of("brokers", "camel:9092"))))));
        assertTrue(CamelComponentOptions.isSet(resolver, "kafka", "brokers"));
        assertFalse(CamelComponentOptions.isSet(resolver, "kafka", "securityProtocol"));
    }

    @Test
    void aConfigurationObjectSetsEveryOption() {
        PropertyResolver resolver = resolver(Map.of(
            "camel.component.kafka.configuration", "#bean:kafkaConfiguration"));
        assertTrue(CamelComponentOptions.isSet(resolver, "kafka", "brokers"));
        assertTrue(CamelComponentOptions.isSet(resolver, "kafka", "securityProtocol"));
        assertFalse(CamelComponentOptions.isSet(resolver, "nats", "servers"));
    }

    @Test
    void aMapOptionWithDottedKeysIsSet() {
        // as in application.properties, where each entry of a map or Properties option is a property of its own
        PropertyResolver resolver = resolver(Map.of(
            "camel.component.paho-mqtt5.ssl-client-props.com.ibm.ssl.protocol", "TLSv1.3",
            "camel.component.kafka.configuration.additional-properties.linger.ms", "5",
            "camel.component.kafka.brokers-extra", "unrelated"));
        assertTrue(CamelComponentOptions.isSet(resolver, "paho-mqtt5", "sslClientProps"));
        assertTrue(CamelComponentOptions.isSet(resolver, "kafka", "additionalProperties"));
        // an option whose name only starts with the name of another
        assertFalse(CamelComponentOptions.isSet(resolver, "kafka", "brokers"));
    }

    @Test
    void optionsOfAComponentDeclaredAsABeanAreSet() {
        PropertyResolver resolver = resolver(Map.of(
            "camel.beans.analytics", "#class:org.apache.camel.component.kafka.KafkaComponent",
            "camel.beans.analytics.configuration.security-protocol", "PLAINTEXT",
            "camel.beans.telemetry.configuration", "#bean:telemetryConfiguration"));
        assertTrue(CamelComponentOptions.isSet(resolver, "analytics", "securityProtocol"));
        assertFalse(CamelComponentOptions.isSet(resolver, "analytics", "brokers"));
        assertFalse(CamelComponentOptions.isSet(resolver, "kafka", "securityProtocol"));
        assertTrue(CamelComponentOptions.isSet(resolver, "telemetry", "brokerUrl"));
    }

    private static PropertyResolver resolver(Map<String, Object> properties) {
        return new PropertySourcePropertyResolver(PropertySource.of(properties));
    }
}
