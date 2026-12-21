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
package io.micronaut.camel.jpa;

import io.micronaut.camel.properties.CamelComponentOptions;
import io.micronaut.camel.requires.RequiresCamelJpa;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.context.exceptions.NonUniqueBeanException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.StringUtils;
import io.micronaut.transaction.TransactionOperations;
import io.micronaut.transaction.hibernate.HibernateTransactionManager;
import jakarta.inject.Singleton;
import jakarta.persistence.EntityManagerFactory;
import org.apache.camel.Component;
import org.apache.camel.component.jpa.JpaComponent;
import org.apache.camel.spi.ComponentCustomizer;
import org.hibernate.Session;

/**
 * Runs the operations of the Camel {@code jpa} component in native Micronaut Hibernate transactions,
 * with a {@link MicronautJpaTransactionStrategy} on the Hibernate transaction manager of Micronaut Data,
 * unless {@code camel.component.jpa.transaction-strategy} is set. When there are several Hibernate
 * transaction managers, the primary one is used.
 *
 * <p>Its {@code EntityManagerFactory}, autowired from the Hibernate {@code SessionFactory} bean,
 * returns entity managers that use the session of the current Micronaut transaction, so that
 * {@code jpa} endpoints join the transactions of transacted routes and of Micronaut code, and roll
 * back with them. Set {@code micronaut.camel.jpa.enabled} to {@code false} to turn this off.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Internal
@RequiresCamelJpa
@Requires(classes = {JpaComponent.class, HibernateTransactionManager.class})
@Requires(beans = HibernateTransactionManager.class)
@Requires(property = JpaComponentCustomizer.ENABLED, notEquals = StringUtils.FALSE)
final class JpaComponentCustomizer implements ComponentCustomizer {

    /**
     * The property that disables the integration with Micronaut Hibernate transactions when {@code false}.
     */
    static final String ENABLED = "micronaut.camel.jpa.enabled";

    private final BeanProvider<TransactionOperations<Session>> transactionOperations;
    private final CamelEntityManagerFactoryAdapter entityManagerFactoryAdapter;
    private final Environment environment;

    /**
     * @param transactionOperations       The Hibernate transaction operations
     * @param entityManagerFactoryAdapter Adapts session factories for Camel
     * @param environment                 The environment
     */
    JpaComponentCustomizer(BeanProvider<TransactionOperations<Session>> transactionOperations,
                           CamelEntityManagerFactoryAdapter entityManagerFactoryAdapter,
                           Environment environment) {
        this.transactionOperations = transactionOperations;
        this.entityManagerFactoryAdapter = entityManagerFactoryAdapter;
        this.environment = environment;
    }

    @Override
    public boolean isEnabled(String name, Component target) {
        return target instanceof JpaComponent;
    }

    @Override
    public void configure(String name, Component target) {
        JpaComponent component = (JpaComponent) target;
        if (component.getTransactionStrategy() == null && !CamelComponentOptions.isSet(environment, name, "transactionStrategy")) {
            try {
                transactionOperations.find(null)
                    .ifPresent(operations -> component.setTransactionStrategy(new MicronautJpaTransactionStrategy(operations)));
            } catch (NonUniqueBeanException e) {
                // several Hibernate transaction managers and none is primary: the application must choose
            }
        }
        // a session factory set on the component, rather than autowired from the registry
        if (component.getEntityManagerFactory() != null) {
            component.setEntityManagerFactory((EntityManagerFactory) entityManagerFactoryAdapter.adapt(component.getEntityManagerFactory()));
        }
    }
}
