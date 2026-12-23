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

import io.micronaut.camel.jdbc.TransactionAwareDataSource.CurrentConnection;
import io.micronaut.camel.registry.CamelBeanAdapter;
import io.micronaut.camel.registry.CamelInternal;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.Qualifier;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.data.connection.ConnectionOperations;
import io.micronaut.data.connection.jdbc.advice.ContextualConnection;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.qualifiers.EachBeanQualifier;
import io.micronaut.inject.qualifiers.PrimaryQualifier;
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
    private static final Argument<ContextualConnection> CONNECTION = Argument.of(ContextualConnection.class);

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
            () -> registration.flatMap(this::findCurrentConnection)
        );
    }

    /**
     * Finds the connection operations and the connection of a data source bean, which Micronaut Data
     * declares for each data source.
     *
     * @param registration The registration of the data source bean
     * @return The current connection, if Micronaut Data declares these beans for the data source
     */
    private Optional<CurrentConnection> findCurrentConnection(BeanRegistration<DataSource> registration) {
        BeanDefinition<DataSource> dataSource = registration.getBeanDefinition();
        // Micronaut cannot create the connection of a primary data source next to another primary one,
        // so only look it up when there is a current connection
        return findBeanOf(dataSource, CONNECTION_OPERATIONS).map(operations -> new CurrentConnection(
            operations,
            SupplierUtil.memoized(() -> findBeanOf(dataSource, CONNECTION).orElseThrow(() ->
                new IllegalStateException("Micronaut Data declares no connection for the data source " + dataSource.getName())))
        ));
    }

    /**
     * Finds the bean of a type that Micronaut Data declares for a data source bean.
     *
     * <p>It is the one qualified by the data source, and never the one of another data source, which
     * would give Camel the connection of that data source, and send the statements to its database. The
     * {@code Connection} that the data source bean returns is looked up by the name {@code default} when
     * the data source is primary, which can be another data source.</p>
     *
     * @param dataSourceDefinition The definition of the data source bean
     * @param type                 The type of the bean
     * @param <T>                  The type of the bean
     * @return The bean, if any
     */
    private <T> Optional<T> findBeanOf(BeanDefinition<DataSource> dataSourceDefinition, Argument<T> type) {
        Collection<BeanDefinition<T>> candidates = beanContext.getBeanDefinitions(type);
        Qualifier<?> qualifier = eachBeanQualifier(dataSourceDefinition);
        for (BeanDefinition<T> candidate : candidates) {
            if (qualifier.equals(candidate.getDeclaredQualifier())) {
                return Optional.of(beanContext.getBean(candidate));
            }
        }
        Collection<BeanDefinition<DataSource>> dataSourceDefinitions = beanContext.getBeanDefinitions(DataSource.class);
        if (candidates.size() == 1 && dataSourceDefinitions.size() == 1 && dataSourceDefinitions.contains(dataSourceDefinition)) {
            // the only data source, with beans that the application declares
            return Optional.of(beanContext.getBean(candidates.iterator().next()));
        }
        return Optional.empty();
    }

    /**
     * @param definition The definition of a bean
     * @return The qualifier that Micronaut gives to the {@code @EachBean} beans of the bean: a bean without
     * a qualifier, for example a {@code DataSource} bean of an application factory, is identified by its
     * definition, unless it is primary
     */
    private static Qualifier<?> eachBeanQualifier(BeanDefinition<?> definition) {
        Qualifier<?> qualifier = definition.getDeclaredQualifier();
        if (qualifier != null) {
            return qualifier;
        }
        return definition.isPrimary() ? PrimaryQualifier.INSTANCE : new EachBeanQualifier<>(definition);
    }
}
