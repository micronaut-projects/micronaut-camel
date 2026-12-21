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

import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Component;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Configuration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A component configured with {@code camel.component.paho-mqtt5.broker-url} connects to that broker,
 * without the credentials of Micronaut MQTT.
 */
@MicronautTest
@Property(name = "mqtt.client.server-uri", value = "ssl://micronaut:8883")
@Property(name = "mqtt.client.user-name", value = "micronaut-user")
@Property(name = "mqtt.client.password", value = "micronaut-secret")
@Property(name = "camel.component.paho-mqtt5.broker-url", value = "tcp://other:1883")
class PahoMqtt5ExplicitBrokerTest {

    @Inject
    CamelContext camelContext;

    @Test
    void theCredentialsOfMicronautMqttAreNotSentToAnotherBroker() {
        PahoMqtt5Configuration configuration = camelContext.getComponent("paho-mqtt5", PahoMqtt5Component.class).getConfiguration();
        assertEquals("tcp://other:1883", configuration.getBrokerUrl());
        assertNull(configuration.getUserName());
        assertNull(configuration.getPassword());
    }
}
