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

import io.micronaut.camel.registry.CamelBeanAdapter;
import io.micronaut.camel.registry.CamelInternal;
import io.micronaut.camel.requires.RequiresCamelJpa;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.StringUtils;
import io.micronaut.transaction.hibernate.HibernateTransactionManager;
import jakarta.inject.Singleton;
import jakarta.persistence.EntityManagerFactory;
import org.apache.camel.component.jpa.JpaComponent;
import org.hibernate.SessionFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gives Camel, for example the {@code entityManagerFactory} option of the {@code jpa} component, an
 * {@link EntityManagerFactory} whose entity managers use the Hibernate session of the current Micronaut
 * transaction, instead of the Hibernate {@link SessionFactory} bean of Micronaut.
 *
 * <p>Micronaut code that injects the session factory still gets the Micronaut bean.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@CamelInternal
@Internal
@RequiresCamelJpa
@Requires(classes = {JpaComponent.class, HibernateTransactionManager.class})
@Requires(beans = HibernateTransactionManager.class)
@Requires(property = JpaComponentCustomizer.ENABLED, notEquals = StringUtils.FALSE)
final class CamelEntityManagerFactoryAdapter implements CamelBeanAdapter {

    private final Map<SessionFactory, EntityManagerFactory> entityManagerFactories = new ConcurrentHashMap<>();

    @Override
    public Object adapt(Object bean) {
        if (bean instanceof SessionFactory sessionFactory && !(bean instanceof TransactionAwareEntityManagerFactory)) {
            return entityManagerFactories.computeIfAbsent(sessionFactory, TransactionAwareEntityManagerFactory::new);
        }
        return bean;
    }
}
