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

import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.component.kafka.KafkaComponent;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The security settings of Micronaut Kafka are those of its cluster: a component or an endpoint that
 * connects to another cluster must not receive them.
 */
@MicronautTest
@Property(name = "kafka.bootstrap.servers", value = "cluster-a:9092")
@Property(name = "kafka.security.protocol", value = "SASL_SSL")
@Property(name = "kafka.sasl.mechanism", value = "PLAIN")
@Property(name = "kafka.sasl.jaas.config", value = "cluster-a-credentials")
@Property(name = "kafka.ssl.truststore.location", value = "/cluster-a/truststore.jks")
@Property(name = "camel.beans.audit", value = "#class:org.apache.camel.component.kafka.KafkaComponent")
@Property(name = "camel.beans.audit.brokers", value = "cluster-b:9092")
class KafkaClusterIsolationTest {

    @Inject
    CamelContext camelContext;

    @Test
    void endpointsOnTheBrokersOfMicronautKafkaUseItsSecuritySettings() {
        Properties properties = KafkaEndpoints.producerProperties(camelContext, "kafka:orders");
        assertEquals("cluster-a:9092", properties.getProperty("bootstrap.servers"));
        assertEquals("SASL_SSL", properties.getProperty("security.protocol"));
        assertEquals("PLAIN", properties.getProperty("sasl.mechanism"));
        assertEquals("cluster-a-credentials", properties.getProperty("sasl.jaas.config"));
        assertEquals("/cluster-a/truststore.jks", properties.getProperty("ssl.truststore.location"));
    }

    @Test
    void endpointsOfAnotherClusterDoNotReceiveTheSecuritySettings() {
        Properties properties = KafkaEndpoints.producerProperties(camelContext, "kafka:audit?brokers=cluster-b:9092");
        assertEquals("cluster-b:9092", properties.getProperty("bootstrap.servers"));
        assertEquals("PLAINTEXT", properties.getProperty("security.protocol"));
        assertNull(properties.getProperty("sasl.jaas.config"));
        assertNull(properties.getProperty("ssl.truststore.location"));
        assertNull(properties.getProperty("sasl.mechanism"));
    }

    @Test
    void endpointOptionsSetToCamelDefaultsAreKept() {
        Properties properties = KafkaEndpoints.producerProperties(camelContext, "kafka:orders?securityProtocol=PLAINTEXT");
        assertEquals("PLAINTEXT", properties.getProperty("security.protocol"));
    }

    @Test
    void componentsWithBrokersOfTheirOwnAreLeftAlone() {
        KafkaComponent audit = camelContext.getComponent("audit", KafkaComponent.class);
        assertEquals("cluster-b:9092", audit.getConfiguration().getBrokers());
        assertFalse(audit.getKafkaClientFactory() instanceof MicronautKafkaClientFactory);

        KafkaComponent kafka = camelContext.getComponent("kafka", KafkaComponent.class);
        assertEquals("cluster-a:9092", kafka.getConfiguration().getBrokers());
        assertInstanceOf(MicronautKafkaClientFactory.class, kafka.getKafkaClientFactory());
    }
}
