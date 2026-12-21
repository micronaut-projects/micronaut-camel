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
package io.micronaut.camel.jdbc;

import io.micronaut.camel.registry.CamelBeanAdapter;
import io.micronaut.camel.registry.CamelInternal;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.data.connection.ConnectionOperations;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.qualifiers.EachBeanQualifier;
import io.micronaut.inject.qualifiers.Qualifiers;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gives Camel a {@link TransactionAwareDataSource} instead of a {@link DataSource} bean wrapped by
 * Micronaut Data.
 *
 * <p>Micronaut Data wraps each {@link DataSource} bean so that {@link DataSource#getConnection()}
 * returns the connection of the current Micronaut transaction or connection, and fails outside of
 * one. Camel components such as {@code sql} and {@code jdbc} open connections themselves, for
 * example when a consumer polls, so Camel gets a data source that returns the current connection
 * when there is one and a new connection from the pool otherwise.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@CamelInternal
@Internal
@Requires(classes = {DelegatingDataSource.class, ConnectionOperations.class})
final class CamelDataSourceAdapter implements CamelBeanAdapter {

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final Argument<ConnectionOperations<Connection>> CONNECTION_OPERATIONS =
        (Argument) Argument.of(ConnectionOperations.class, Connection.class);

    private static final String DEFAULT = "default";

    private final BeanContext beanContext;
    private final Map<DataSource, DataSource> dataSources = new ConcurrentHashMap<>();

    /**
     * @param beanContext The bean context
     */
    CamelDataSourceAdapter(BeanContext beanContext) {
        this.beanContext = beanContext;
    }

    @Override
    public Object adapt(Object bean) {
        if (bean instanceof DelegatingDataSource dataSource && !(bean instanceof TransactionAwareDataSource)) {
            return dataSources.computeIfAbsent(dataSource, this::transactionAware);
        }
        return bean;
    }

    private DataSource transactionAware(DataSource dataSource) {
        Optional<BeanRegistration<DataSource>> registration = beanContext.findBeanRegistration(dataSource);
        return new TransactionAwareDataSource(
            DelegatingDataSource.unwrapDataSource(dataSource),
            () -> registration.flatMap(this::findConnectionOperations)
        );
    }

    /**
     * Finds the connection operations of a data source bean, which Micronaut Data declares for each
     * data source.
     *
     * <p>The name of a data source bean is not enough: a data source without a name, for example a
     * {@code DataSource} bean of an application factory, is registered as {@code Primary}, and its
     * connection operations are qualified by its bean definition.</p>
     *
     * <p>The operations of the default data source are only used for the default data source, so that a
     * secondary data source never gets the connection of a transaction of the default one.</p>
     *
     * @param registration The registration of the data source bean
     * @return The connection operations, if Micronaut Data declares them for the data source
     */
    private Optional<ConnectionOperations<Connection>> findConnectionOperations(BeanRegistration<DataSource> registration) {
        Collection<BeanDefinition<ConnectionOperations<Connection>>> candidates = beanContext.getBeanDefinitions(CONNECTION_OPERATIONS);
        BeanDefinition<DataSource> dataSourceDefinition = registration.getBeanDefinition();
        for (BeanDefinition<ConnectionOperations<Connection>> candidate : candidates) {
            if (candidate.getDeclaredQualifier() instanceof EachBeanQualifier<?> qualifier
                && qualifier.getBeanDefinition().equals(dataSourceDefinition)) {
                return Optional.of(beanContext.getBean(candidate));
            }
        }
        String name = registration.getIdentifier().getName();
        boolean defaultDataSource = name.equalsIgnoreCase("primary") || name.equalsIgnoreCase(DEFAULT) || dataSourceDefinition.isPrimary();
        if (!defaultDataSource) {
            // only the operations of this data source: the ones of another data source would give Camel the
            // connection of that data source, and send the statements to its database
            return beanContext.findBean(CONNECTION_OPERATIONS, Qualifiers.byName(name));
        }
        Optional<ConnectionOperations<Connection>> defaultOperations = beanContext.findBean(CONNECTION_OPERATIONS, Qualifiers.byName(DEFAULT));
        if (defaultOperations.isPresent()) {
            return defaultOperations;
        }
        if (candidates.size() == 1 && beanContext.getBeanDefinitions(DataSource.class).size() == 1) {
            // the only data source
            return Optional.of(beanContext.getBean(candidates.iterator().next()));
        }
        return Optional.empty();
    }
}
