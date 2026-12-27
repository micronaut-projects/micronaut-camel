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
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Components declared with {@code camel.beans.*} without brokers of their own connect to the brokers of
 * Micronaut Kafka, and keep the options that they set, even to Camel's default.
 */
@MicronautTest
@Property(name = "kafka.bootstrap.servers", value = "micronaut:9092")
@Property(name = "kafka.security.protocol", value = "SASL_SSL")
@Property(name = "camel.beans.inherited", value = "#class:org.apache.camel.component.kafka.KafkaComponent")
@Property(name = "camel.beans.plaintext", value = "#class:org.apache.camel.component.kafka.KafkaComponent")
@Property(name = "camel.beans.plaintext.configuration.security-protocol", value = "PLAINTEXT")
class KafkaNamedComponentOptionsTest {

    @Inject
    CamelContext camelContext;

    @Test
    void aNamedComponentInheritsTheSettingsOfMicronautKafka() {
        Properties properties = KafkaEndpoints.producerProperties(camelContext, "inherited:orders");
        assertEquals("micronaut:9092", properties.getProperty("bootstrap.servers"));
        assertEquals("SASL_SSL", properties.getProperty("security.protocol"));
    }

    @Test
    void aNamedComponentKeepsTheOptionsItSets() {
        Properties properties = KafkaEndpoints.producerProperties(camelContext, "plaintext:orders");
        assertEquals("micronaut:9092", properties.getProperty("bootstrap.servers"));
        assertEquals("PLAINTEXT", properties.getProperty("security.protocol"));
    }
}
