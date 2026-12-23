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

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.mqtt.config.MqttSSLConfiguration;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Component;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Configuration;
import org.apache.camel.component.paho.mqtt5.PahoMqtt5Endpoint;
import org.junit.jupiter.api.Test;

import javax.net.SocketFactory;
import javax.net.ssl.HostnameVerifier;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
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

    private static final Map<String, String> MICRONAUT_SSL_PROPERTIES = Map.of(
        "com.ibm.ssl.protocol", "TLSv1.3", "com.ibm.ssl.contextProvider", "SunJSSE");

    @Inject
    CamelContext camelContext;

    @Inject
    TestSslConfiguration ssl;

    @Inject
    @Named("otherSslProperties")
    Properties otherSslProperties;

    @Test
    void theComponentConnectsToMicronautsServerWithItsSettings() {
        PahoMqtt5Configuration configuration = camelContext.getComponent("paho-mqtt5", PahoMqtt5Component.class).getConfiguration();
        assertEquals("ssl://micronaut:8883", configuration.getBrokerUrl());
        assertEquals("micronaut-user", configuration.getUserName());
        assertEquals("micronaut-secret", configuration.getPassword());
        assertSame(ssl.getSocketFactory(), configuration.getSocketFactory());
        // its endpoints would share them: each endpoint has its own
        assertNull(configuration.getSslClientProps());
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
        assertEquals(MICRONAUT_SSL_PROPERTIES, configuration.getSslClientProps());
        assertNotSame(configuration.getSslClientProps(), endpoint("paho-mqtt5:readings?clientId=same-server-2").getSslClientProps());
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

    @Test
    void endpointsOfAnotherServerKeepTheirOwnSettingsInAnyCase() {
        PahoMqtt5Configuration configuration = endpoint(
            "paho-mqtt5:readings?brokerUrl=tcp://other:1883&user-name=other-user&SSL-client-props=#otherSslProperties&clientId=any-case");
        assertEquals("other-user", configuration.getUserName());
        assertSame(otherSslProperties, configuration.getSslClientProps());
        assertNull(configuration.getPassword());
    }

    @Test
    void anSslEntryOfAnEndpointOfMicronautsServerIsItsOwn() {
        PahoMqtt5Configuration configuration = endpoint(
            "paho-mqtt5:readings?sslClientProps[com.ibm.ssl.enabledCipherSuites]=TLS_AES_128_GCM_SHA256&clientId=ssl-entry");
        assertEquals("TLSv1.3", configuration.getSslClientProps().getProperty("com.ibm.ssl.protocol"));
        assertEquals("TLS_AES_128_GCM_SHA256", configuration.getSslClientProps().getProperty("com.ibm.ssl.enabledCipherSuites"));
        assertNull(componentSslProperties());
    }

    @Test
    void anSslEntryOfAnEndpointTakesPrecedenceOverTheOneOfMicronautsServer() {
        PahoMqtt5Configuration configuration = endpoint(
            "paho-mqtt5:readings?sslClientProps[com.ibm.ssl.protocol]=TLSv1.2&clientId=ssl-override");
        assertEquals(Map.of("com.ibm.ssl.protocol", "TLSv1.2", "com.ibm.ssl.contextProvider", "SunJSSE"), configuration.getSslClientProps());
    }

    @Test
    void endpointsCreatedAtTheSameTimeOnlyHaveTheirOwnSslEntries() throws Exception {
        List<Callable<Properties>> endpoints = IntStream.range(0, 200)
            .<Callable<Properties>>mapToObj(i -> () -> endpoint("paho-mqtt5:readings?"
                + (i % 2 == 0 ? "" : "brokerUrl=tcp://other:1883&")
                + "sslClientProps[entry" + i + "]=" + i + "&clientId=concurrent-" + i).getSslClientProps())
            .toList();
        try (ExecutorService executor = Executors.newFixedThreadPool(16)) {
            List<Future<Properties>> created = executor.invokeAll(endpoints);
            for (int i = 0; i < created.size(); i++) {
                Properties expected = new Properties();
                if (i % 2 == 0) {
                    expected.putAll(MICRONAUT_SSL_PROPERTIES);
                }
                expected.setProperty("entry" + i, String.valueOf(i));
                assertEquals(expected, created.get(i).get());
            }
        }
    }

    @Test
    void anEndpointOfAnotherServerOnlyHasItsOwnSslEntries() {
        PahoMqtt5Configuration configuration = endpoint(
            "paho-mqtt5:readings?brokerUrl=tcp://other:1883&sslClientProps.com.ibm.ssl.protocol=TLSv1.2&clientId=other-ssl-entry");
        Properties expected = new Properties();
        expected.setProperty("com.ibm.ssl.protocol", "TLSv1.2");
        assertEquals(expected, configuration.getSslClientProps());
        assertNull(componentSslProperties());
        assertEquals("TLSv1.3", ssl.getSSLProperties().getProperty("com.ibm.ssl.protocol"));
    }

    private Properties componentSslProperties() {
        return camelContext.getComponent("paho-mqtt5", PahoMqtt5Component.class).getConfiguration().getSslClientProps();
    }

    private PahoMqtt5Configuration endpoint(String uri) {
        return camelContext.getEndpoint(uri, PahoMqtt5Endpoint.class).getConfiguration();
    }

    @Factory
    @Requires(property = "spec.name", value = "PahoMqtt5CredentialIsolationTest")
    static class OtherSslProperties {

        @Singleton
        @Named("otherSslProperties")
        Properties otherSslProperties() {
            Properties properties = new Properties();
            properties.setProperty("com.ibm.ssl.protocol", "TLSv1.2");
            return properties;
        }
    }

    /**
     * The client configuration of Micronaut MQTT, whose socket factory micronaut-mqtt-ssl creates.
     */
    @Singleton
    @Requires(property = "spec.name", value = "PahoMqtt5CredentialIsolationTest")
    static class TestSslConfiguration implements MqttSSLConfiguration {

        private SocketFactory socketFactory = SocketFactory.getDefault();
        private Properties properties = sslProperties();
        private HostnameVerifier hostnameVerifier = (host, session) -> true;
        private boolean hostnameVerification = true;

        /**
         * One of the properties is inherited, and another overrides the one that would be.
         */
        private static Properties sslProperties() {
            Properties defaults = new Properties();
            defaults.setProperty("com.ibm.ssl.protocol", "TLSv1.1");
            defaults.setProperty("com.ibm.ssl.contextProvider", "SunJSSE");
            Properties properties = new Properties(defaults);
            properties.setProperty("com.ibm.ssl.protocol", "TLSv1.3");
            return properties;
        }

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
