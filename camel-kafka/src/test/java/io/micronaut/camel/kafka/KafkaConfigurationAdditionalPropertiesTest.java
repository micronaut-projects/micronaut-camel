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
 * A client property set with the additional properties of the component's configuration object keeps its
 * value, even Camel's default.
 */
@MicronautTest
@Property(name = "kafka.bootstrap.servers", value = "micronaut:9092")
@Property(name = "kafka.security.protocol", value = "SASL_SSL")
@Property(name = "camel.component.kafka.configuration.additional-properties[security.protocol]", value = "PLAINTEXT")
class KafkaConfigurationAdditionalPropertiesTest {

    @Inject
    CamelContext camelContext;

    @Test
    void additionalPropertiesOfTheConfigurationAreKept() {
        Properties properties = KafkaEndpoints.producerProperties(camelContext, "kafka:orders");
        assertEquals("PLAINTEXT", properties.getProperty("security.protocol"));
    }
}
