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
package io.micronaut.camel.jms.connection;

import io.micronaut.camel.BeanProviders;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.Qualifier;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.BeanType;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.jms.pool.JMSConnectionPool;
import jakarta.inject.Singleton;
import jakarta.jms.ConnectionFactory;
import org.jspecify.annotations.Nullable;

import java.util.stream.Stream;

/**
 * Selects the {@link ConnectionFactory} bean of a Camel JMS component.
 *
 * <p>Micronaut JMS registers two connection factories per broker: the factory of the JMS client and
 * a {@link JMSConnectionPool} that decorates it, both named after the broker, such as
 * {@code activeMqArtemisConnectionFactory}. Camel only autowires a connection factory when there is
 * exactly one, so the components are given the client's factory: Spring JMS, which camel-jms is built
 * on, manages connections and sessions itself, whereas the pool hands out shared, already started
 * connections and fails when it is exhausted. {@link CamelJmsConfiguration} selects the pool instead, or
 * a broker by name when there are several.</p>
 *
 * <p>The JMS, Simple JMS and AMQP integrations share it, so it is part of micronaut-camel-core:
 * micronaut-camel-sjms then needs neither camel-jms nor Spring JMS.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
@Singleton
@Requires(classes = {ConnectionFactory.class, JMSConnectionPool.class})
@Requires(property = JmsConnectionFactories.ENABLED, notEquals = StringUtils.FALSE)
public final class JmsConnectionFactories {

    /**
     * The property that disables the integration with Micronaut JMS when {@code false}.
     */
    static final String ENABLED = CamelJmsConfiguration.PREFIX + ".enabled";

    private final CamelJmsConfiguration configuration;
    private final BeanProvider<ConnectionFactory> connectionFactories;

    /**
     * @param configuration       The configuration
     * @param connectionFactories The connection factories, of the JMS clients and the pools
     */
    JmsConnectionFactories(CamelJmsConfiguration configuration, BeanProvider<ConnectionFactory> connectionFactories) {
        this.configuration = configuration;
        this.connectionFactories = connectionFactories;
    }

    /**
     * Selects a connection factory of Micronaut JMS: the factory of the JMS client, or its pool when
     * {@link CamelJmsConfiguration#isPooled()}, of the broker named by
     * {@link CamelJmsConfiguration#getConnectionFactory()} when it is set.
     *
     * @return The connection factory, or {@code null} when none or several match
     */
    public @Nullable ConnectionFactory select() {
        Qualifier<ConnectionFactory> pooled = new Pooled(configuration.isPooled());
        String name = configuration.getConnectionFactory();
        return BeanProviders.findSingle(connectionFactories,
            name == null ? pooled : Qualifiers.byQualifiers(Qualifiers.byName(name), pooled)).orElse(null);
    }

    /**
     * Selects a connection factory of a type, such as the Qpid JMS factory of the AMQP component: the
     * one named by {@link CamelJmsConfiguration#getConnectionFactory()}, when it is set and there is a
     * factory of the type with that name, otherwise the only factory of the type, or the primary one
     * when there are several.
     *
     * @param provider The connection factories of the type
     * @param <T>      The type of connection factory
     * @return The connection factory, or {@code null} when none or several match
     */
    public <T extends ConnectionFactory> @Nullable T select(BeanProvider<T> provider) {
        String name = configuration.getConnectionFactory();
        return (name == null ? BeanProviders.findSingle(provider, null)
            : BeanProviders.findSingle(provider, Qualifiers.byName(name)).or(() -> BeanProviders.findSingle(provider, null)))
            .orElse(null);
    }

    /**
     * Selects the pools of Micronaut JMS, or the other connection factories, by the type of their definition,
     * so that no connection factory is created to be left out.
     *
     * @param pooled Whether to select the pools
     */
    private record Pooled(boolean pooled) implements Qualifier<ConnectionFactory> {
        @Override
        public <B extends BeanType<ConnectionFactory>> Stream<B> reduce(Class<ConnectionFactory> beanType, Stream<B> candidates) {
            return candidates.filter(candidate -> JMSConnectionPool.class.isAssignableFrom(candidate.getBeanType()) == pooled);
        }
    }
}
