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
import io.micronaut.context.annotation.Requires;
import io.micronaut.mqtt.config.MqttSSLConfiguration;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Component;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Configuration;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Endpoint;
import org.junit.jupiter.api.Test;

import javax.net.SocketFactory;
import javax.net.ssl.HostnameVerifier;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The credentials and SSL settings of Micronaut MQTT belong to its server: a component or an endpoint
 * that connects to another server must not receive them.
 */
@MicronautTest
@Property(name = "spec.name", value = "PahoMqtt5CredentialIsolationTest")
@Property(name = "mqtt.client.server-uri", value = "ssl://micronaut:8883")
@Property(name = "mqtt.client.user-name", value = "micronaut-user")
@Property(name = "mqtt.client.password", value = "micronaut-secret")
@Property(name = "camel.beans.telemetry", value = "#class:org.apache.camel.component.paho.mqtt5.PahoMqtt5Component")
@Property(name = "camel.beans.telemetry.configuration.broker-url", value = "tcp://other:1883")
class PahoMqtt5CredentialIsolationTest {

    @Inject
    CamelContext camelContext;

    @Inject
    TestSslConfiguration ssl;

    @Test
    void theComponentConnectsToMicronautsServerWithItsSettings() {
        PahoMqtt5Configuration configuration = camelContext.getComponent("paho-mqtt5", PahoMqtt5Component.class).getConfiguration();
        assertEquals("ssl://micronaut:8883", configuration.getBrokerUrl());
        assertEquals("micronaut-user", configuration.getUserName());
        assertEquals("micronaut-secret", configuration.getPassword());
        assertSame(ssl.getSocketFactory(), configuration.getSocketFactory());
        assertSame(ssl.getSSLProperties(), configuration.getSslClientProps());
        assertSame(ssl.getSSLHostnameVerifier(), configuration.getSslHostnameVerifier());
    }

    @Test
    void aComponentWithAServerOfItsOwnGetsNoSettings() {
        PahoMqtt5Configuration configuration = camelContext.getComponent("telemetry", PahoMqtt5Component.class).getConfiguration();
        assertEquals("tcp://other:1883", configuration.getBrokerUrl());
        assertNull(configuration.getUserName());
        assertNull(configuration.getPassword());
        assertNull(configuration.getSocketFactory());
        assertNull(configuration.getSslClientProps());
        assertNull(configuration.getSslHostnameVerifier());
    }

    @Test
    void endpointsOfMicronautsServerHaveItsSettings() {
        PahoMqtt5Configuration configuration = endpoint("paho-mqtt5:readings?clientId=same-server");
        assertEquals("micronaut-user", configuration.getUserName());
        assertEquals("micronaut-secret", configuration.getPassword());
        assertSame(ssl.getSocketFactory(), configuration.getSocketFactory());
    }

    @Test
    void endpointsOfAnotherServerDoNotInheritTheSettings() {
        PahoMqtt5Configuration configuration = endpoint("paho-mqtt5:readings?brokerUrl=tcp://other:1883&clientId=other-server");
        assertNull(configuration.getUserName());
        assertNull(configuration.getPassword());
        assertNull(configuration.getSocketFactory());
        assertNull(configuration.getSslClientProps());
        assertNull(configuration.getSslHostnameVerifier());

        configuration = endpoint("paho-mqtt5:readings?serverURIs=tcp://other:1883&clientId=other-servers");
        assertNull(configuration.getUserName());
        assertNull(configuration.getPassword());
    }

    @Test
    void endpointsOfAnotherServerKeepTheirOwnSettings() {
        PahoMqtt5Configuration configuration = endpoint("paho-mqtt5:readings?brokerUrl=tcp://other:1883&userName=other-user&clientId=own-settings");
        assertEquals("other-user", configuration.getUserName());
        assertNull(configuration.getPassword());
    }

    private PahoMqtt5Configuration endpoint(String uri) {
        return camelContext.getEndpoint(uri, PahoMqtt5Endpoint.class).getConfiguration();
    }

    /**
     * The client configuration of Micronaut MQTT, whose socket factory micronaut-mqtt-ssl creates.
     */
    @Singleton
    @Requires(property = "spec.name", value = "PahoMqtt5CredentialIsolationTest")
    static class TestSslConfiguration implements MqttSSLConfiguration {

        private SocketFactory socketFactory = SocketFactory.getDefault();
        private Properties properties = new Properties();
        private HostnameVerifier hostnameVerifier = (host, session) -> true;
        private boolean hostnameVerification = true;

        @Override
        public SocketFactory getSocketFactory() {
            return socketFactory;
        }

        @Override
        public void setSocketFactory(SocketFactory socketFactory) {
            this.socketFactory = socketFactory;
        }

        @Override
        public Properties getSSLProperties() {
            return properties;
        }

        @Override
        public void setSSLProperties(Properties props) {
            this.properties = props;
        }

        @Override
        public boolean isHttpsHostnameVerificationEnabled() {
            return hostnameVerification;
        }

        @Override
        public void setHttpsHostnameVerificationEnabled(boolean httpsHostnameVerificationEnabled) {
            this.hostnameVerification = httpsHostnameVerificationEnabled;
        }

        @Override
        public HostnameVerifier getSSLHostnameVerifier() {
            return hostnameVerifier;
        }

        @Override
        public void setSSLHostnameVerifier(HostnameVerifier hostnameVerifier) {
            this.hostnameVerifier = hostnameVerifier;
        }
    }
}
