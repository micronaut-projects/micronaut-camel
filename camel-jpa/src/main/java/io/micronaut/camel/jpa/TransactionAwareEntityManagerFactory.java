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

import io.micronaut.core.annotation.Internal;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.engine.spi.SessionFactoryDelegatingImpl;
import org.hibernate.engine.spi.SessionFactoryImplementor;

import java.util.Map;

/**
 * The {@link jakarta.persistence.EntityManagerFactory} that the Camel {@code jpa} component gets for a
 * Hibernate {@link SessionFactory} of Micronaut.
 *
 * <p>Its entity managers use the Hibernate session of the current Micronaut transaction or connection
 * when there is one, which Micronaut flushes, commits or rolls back and closes, and a session of their
 * own otherwise. The {@code jpa} component runs its operations through a
 * {@link MicronautJpaTransactionStrategy}, in Micronaut transactions, so they use the sessions of these
 * transactions.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class TransactionAwareEntityManagerFactory extends SessionFactoryDelegatingImpl {

    /**
     * @param sessionFactory The session factory of Micronaut
     */
    TransactionAwareEntityManagerFactory(SessionFactory sessionFactory) {
        super(sessionFactory.unwrap(SessionFactoryImplementor.class));
    }

    @Override
    public Session createEntityManager() {
        return new TransactionAwareEntityManager(this, super::createEntityManager);
    }

    @Override
    @SuppressWarnings("rawtypes") // like the overridden method
    public Session createEntityManager(Map map) {
        return new TransactionAwareEntityManager(this, () -> super.createEntityManager(map));
    }

    @Override
    public void close() {
        // the session factory belongs to Micronaut, which closes it
    }

    @Override
    public String toString() {
        return "TransactionAwareEntityManagerFactory[" + delegate() + "]";
    }
}
