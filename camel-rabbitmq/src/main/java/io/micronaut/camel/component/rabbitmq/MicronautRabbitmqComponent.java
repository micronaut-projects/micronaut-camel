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
package io.micronaut.camel.component.rabbitmq;

import io.micronaut.camel.BeanProviders;
import io.micronaut.context.BeanProvider;
import io.micronaut.core.annotation.ReflectiveAccess;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.rabbitmq.annotation.RabbitConnection;
import io.micronaut.rabbitmq.connect.ChannelPool;
import io.micronaut.rabbitmq.connect.RabbitConnectionFactoryConfig;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.Endpoint;
import org.apache.camel.spi.Metadata;
import org.apache.camel.support.DefaultHeaderFilterStrategy;
import org.apache.camel.support.HeaderFilterStrategyComponent;
import org.apache.camel.util.PropertiesHelper;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * The {@code micronaut-rabbitmq} Camel component. It sends messages to a RabbitMQ exchange and consumes
 * them from queues, {@code micronaut-rabbitmq:orders?queues=shipping&routingKey=order}, with the
 * connections and channels of Micronaut RabbitMQ, {@code rabbitmq.*}, and without Spring.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Named(MicronautRabbitmqComponent.SCHEME)
@ReflectiveAccess
public class MicronautRabbitmqComponent extends HeaderFilterStrategyComponent {

    /**
     * The scheme of the component.
     */
    public static final String SCHEME = "micronaut-rabbitmq";

    private static final Duration DEFAULT_CONFIRM_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DEFAULT_REPLY_TIMEOUT = Duration.ofSeconds(10);

    private final BeanProvider<ChannelPool> channelPools;
    private final BeanProvider<RabbitConnectionFactoryConfig> configurations;

    @Metadata(description = "The name of the Micronaut RabbitMQ connection to use, by default the only one, the primary one or the one named default.")
    private @Nullable String connection;
    @Metadata(description = "Whether endpoints declare their exchange, their queues and the bindings between them.", defaultValue = "false")
    private boolean autoDeclare;

    /**
     * @param channelPools   The channel pools of the connections
     * @param configurations The configuration of the connections
     */
    MicronautRabbitmqComponent(BeanProvider<ChannelPool> channelPools, BeanProvider<RabbitConnectionFactoryConfig> configurations) {
        this.channelPools = channelPools;
        this.configurations = configurations;
        DefaultHeaderFilterStrategy strategy = new DefaultHeaderFilterStrategy();
        strategy.setLowerCase(true);
        // the headers of Camel stay in the application, and a message cannot set them
        strategy.setInFilterStartsWith("camel");
        strategy.setOutFilterStartsWith("camel");
        setHeaderFilterStrategy(strategy);
    }

    @Override
    protected Endpoint createEndpoint(String uri, String remaining, Map<String, Object> parameters) throws Exception {
        if (remaining.isEmpty()) {
            throw new IllegalArgumentException("The endpoint needs an exchange, such as " + SCHEME + ":orders, or "
                + SCHEME + ":" + MicronautRabbitmqEndpoint.DEFAULT_EXCHANGE + " for the default exchange");
        }
        MicronautRabbitmqEndpoint endpoint = new MicronautRabbitmqEndpoint(uri, this, remaining);
        endpoint.setConnection(connection);
        endpoint.setAutoDeclare(autoDeclare);
        endpoint.setArgs(PropertiesHelper.extractProperties(parameters, "arg."));
        setEndpointHeaderFilterStrategy(endpoint);
        setProperties(endpoint, parameters);
        return endpoint;
    }

    /**
     * @return The name of the Micronaut RabbitMQ connection, or {@code null} for the default one
     */
    public @Nullable String getConnection() {
        return connection;
    }

    /**
     * @param connection The name of the Micronaut RabbitMQ connection that endpoints use by default
     */
    public void setConnection(@Nullable String connection) {
        this.connection = connection;
    }

    /**
     * @return Whether endpoints declare their exchange, queues and bindings by default
     */
    public boolean isAutoDeclare() {
        return autoDeclare;
    }

    /**
     * @param autoDeclare Whether endpoints declare their exchange, queues and bindings by default
     */
    public void setAutoDeclare(boolean autoDeclare) {
        this.autoDeclare = autoDeclare;
    }

    /**
     * Finds a connection of Micronaut RabbitMQ, connecting to the broker the first time.
     *
     * @param name The name of the connection, or {@code null} for the only one, the primary one or, as for the
     *             listeners and clients of Micronaut RabbitMQ, the one named {@code default}
     * @return The connection
     */
    final RabbitmqBroker broker(@Nullable String name) {
        String connectionName = name != null ? name : RabbitConnection.DEFAULT_CONNECTION;
        Optional<ChannelPool> single = name == null ? BeanProviders.findSingle(channelPools, null) : Optional.empty();
        ChannelPool channels = single
            .or(() -> BeanProviders.findSingle(channelPools, Qualifiers.byName(connectionName)))
            .orElseThrow(() -> new IllegalStateException("There is no Micronaut RabbitMQ connection named '" + connectionName
                + "': set the 'connection' option to one configured with rabbitmq.*"));
        Optional<RabbitConnectionFactoryConfig> configuration = BeanProviders.findSingle(configurations, Qualifiers.byName(channels.getName()));
        return new RabbitmqBroker(
            channels,
            configuration.map(RabbitConnectionFactoryConfig::getConfirmTimeout).orElse(DEFAULT_CONFIRM_TIMEOUT),
            configuration.flatMap(c -> c.getRpc().getTimeout()).orElse(DEFAULT_REPLY_TIMEOUT)
        );
    }
}
