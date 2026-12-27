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

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The security protocol that Camel derives from the authentication type of a component or of an endpoint
 * keeps its value, even Camel's default.
 */
@MicronautTest
@Property(name = "kafka.bootstrap.servers", value = "micronaut:9092")
@Property(name = "kafka.security.protocol", value = "SASL_SSL")
@Property(name = "camel.beans.unsecured", value = "#class:org.apache.camel.component.kafka.KafkaComponent")
@Property(name = "camel.beans.unsecured.configuration.sasl-auth-type", value = "NONE")
class KafkaSaslAuthTypeTest {

    @Inject
    CamelContext camelContext;

    @Test
    void otherwiseTheSecurityProtocolOfMicronautKafkaApplies() {
        assertEquals("SASL_SSL", KafkaEndpoints.producerProperties(camelContext, "kafka:orders").getProperty("security.protocol"));
    }

    @Test
    void theAuthenticationTypeOfTheComponentIsKept() {
        assertEquals("PLAINTEXT", KafkaEndpoints.producerProperties(camelContext, "unsecured:orders").getProperty("security.protocol"));
    }

    @Test
    void theAuthenticationTypeOfAnEndpointIsKept() {
        assertEquals("PLAINTEXT",
            KafkaEndpoints.producerProperties(camelContext, "kafka:orders?saslAuthType=NONE").getProperty("security.protocol"));
    }
}
