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

import io.micronaut.camel.BeanProviders;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.mqtt.config.MqttSSLConfiguration;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import javax.net.SocketFactory;
import javax.net.ssl.HostnameVerifier;
import java.util.Properties;

/**
 * The SSL settings of the Micronaut MQTT client: the socket factory that the micronaut-mqtt-ssl module
 * creates from {@code mqtt.client.ssl.*}, the SSL properties and the host name verifier, which the
 * Paho clients of Micronaut MQTT ({@code micronaut-mqttv5}, {@code micronaut-mqttv3}) expose as their
 * {@link MqttSSLConfiguration}. This bean is separate from {@link PahoMqtt5ComponentCustomizer}, which
 * applies without Micronaut MQTT on the classpath.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
@Singleton
@Requires(classes = MqttSSLConfiguration.class)
@Requires(beans = MqttSSLConfiguration.class)
final class MqttSslSettings {

    private final BeanProvider<MqttSSLConfiguration> configurations;

    /**
     * @param configurations The SSL configurations of the clients of Micronaut MQTT
     */
    MqttSslSettings(BeanProvider<MqttSSLConfiguration> configurations) {
        this.configurations = configurations;
    }

    /**
     * @return The SSL settings, or {@code null} when there are several clients and none is primary
     */
    @Nullable Ssl get() {
        return BeanProviders.findSingle(configurations, null)
            .map(configuration -> new Ssl(configuration.getSocketFactory(), configuration.getSSLProperties(), configuration.getSSLHostnameVerifier()))
            .orElse(null);
    }

    /**
     * The SSL settings of a client.
     *
     * @param socketFactory     The socket factory
     * @param properties        The SSL properties
     * @param hostnameVerifier  The host name verifier
     */
    record Ssl(@Nullable SocketFactory socketFactory, @Nullable Properties properties, @Nullable HostnameVerifier hostnameVerifier) {
    }
}
