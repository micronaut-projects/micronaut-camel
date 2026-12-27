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

import io.micronaut.context.annotation.Property;
import io.micronaut.data.connection.ConnectionOperations;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.apache.camel.CamelContext;
import org.apache.camel.component.jpa.JpaComponent;
import org.apache.camel.component.jpa.TransactionStrategy;
import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.engine.spi.SessionImplementor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The entity managers that the {@code jpa} component gets, in and outside of Micronaut transactions.
 */
@MicronautTest(transactional = false)
@Property(name = "datasources.default.url", value = "jdbc:h2:mem:camelEntityManagers;DB_CLOSE_DELAY=-1")
@Property(name = "datasources.default.username", value = "sa")
@Property(name = "datasources.default.password", value = "")
@Property(name = "datasources.default.driver-class-name", value = "org.h2.Driver")
@Property(name = "jpa.default.entity-scan.packages", value = "io.micronaut.camel.jpa")
@Property(name = "jpa.default.properties.hibernate.hbm2ddl.auto", value = "create")
class TransactionAwareEntityManagerFactoryTest {

    private static final String COUNT = "select count(h) from Horse h";

    @Inject
    SessionFactory sessionFactory;

    @Inject
    TransactionOperations<Session> transactionOperations;

    @Inject
    ConnectionOperations<Session> connectionOperations;

    @Inject
    CamelContext camelContext;

    @Inject
    JpaComponentCustomizer customizer;

    private EntityManagerFactory factory;

    @BeforeEach
    void createFactory() {
        factory = new TransactionAwareEntityManagerFactory(sessionFactory);
        transactionOperations.executeWrite(status -> status.getConnection().createMutationQuery("delete from Horse").executeUpdate());
    }

    @Test
    void anEntityManagerOutsideATransactionManagesItsOwn() {
        EntityManager entityManager = factory.createEntityManager();

        entityManager.getTransaction().begin();
        entityManager.persist(new Horse("Varenne"));
        entityManager.getTransaction().commit();

        assertEquals(1L, entityManager.createQuery(COUNT, Long.class).getSingleResult());
        SessionImplementor own = entityManager.unwrap(SessionImplementor.class);
        assertTrue(own.isOpen());

        entityManager.close();

        assertFalse(own.isOpen());
        assertFalse(entityManager.isOpen());
        assertThrows(IllegalStateException.class, () -> entityManager.createQuery(COUNT, Long.class));
        assertEquals(1L, horses());
    }

    @Test
    void anUnusedEntityManagerCloses() {
        EntityManager entityManager = factory.createEntityManager();

        entityManager.close();

        assertFalse(entityManager.isOpen());
    }

    @Test
    void anEntityManagerInATransactionUsesItsSession() {
        transactionOperations.executeWrite(status -> {
            EntityManager entityManager = factory.createEntityManager();
            assertSame(status.getConnection(), entityManager.unwrap(SessionImplementor.class));

            // already joined, and only Micronaut begins and ends the transaction
            entityManager.joinTransaction();
            assertTrue(entityManager.isJoinedToTransaction());
            assertThrows(IllegalStateException.class, entityManager::getTransaction);
            entityManager.persist(new Horse("Seabiscuit"));

            entityManager.close();

            assertTrue(status.getConnection().isOpen());
            assertEquals(1L, status.getConnection().createQuery(COUNT, Long.class).getSingleResult());
            status.setRollbackOnly();
            return null;
        });

        assertEquals(0L, horses());
    }

    @Test
    void anEntityManagerInAConnectionWithoutATransactionUsesItsSession() {
        connectionOperations.executeRead(status -> {
            EntityManager entityManager = factory.createEntityManager();
            assertSame(status.getConnection(), entityManager.unwrap(SessionImplementor.class));
            // there is none to join
            entityManager.joinTransaction();
            assertFalse(entityManager.isJoinedToTransaction());
            return null;
        });
    }

    @Test
    void exceptionsOfHibernateAreThrownAsTheyAre() {
        try (EntityManager entityManager = factory.createEntityManager()) {
            assertThrows(IllegalArgumentException.class, () -> entityManager.createQuery("select nothing", Long.class));
        }
    }

    @Test
    void eachEntityManagerHasItsOwnIdentity() {
        EntityManagerFactory other = new TransactionAwareEntityManagerFactory(sessionFactory);
        assertEquals(factory, factory);
        assertNotEquals(factory, other);
        assertEquals(factory.hashCode(), factory.hashCode());
        assertTrue(factory.toString().startsWith("TransactionAwareEntityManagerFactory["), factory.toString());

        try (EntityManager entityManager = factory.createEntityManager(); EntityManager second = factory.createEntityManager()) {
            assertEquals(entityManager, entityManager);
            assertNotEquals(entityManager, second);
            assertEquals(entityManager.hashCode(), entityManager.hashCode());
            assertSame(factory, entityManager.getEntityManagerFactory());
            assertTrue(entityManager.toString().startsWith("TransactionAwareEntityManager["), entityManager.toString());
        }
    }

    @Test
    void theOptionsOfAnEntityManagerAreKept() {
        Map<String, Object> properties = Map.of("org.hibernate.flushMode", FlushMode.MANUAL);
        try (EntityManager entityManager = factory.createEntityManager(properties)) {
            assertEquals(FlushMode.MANUAL, entityManager.unwrap(SessionImplementor.class).getHibernateFlushMode());
        }
    }

    @Test
    void camelDoesNotCloseTheSessionFactoryOfMicronaut() {
        factory.close();

        assertTrue(sessionFactory.isOpen());
        assertTrue(factory.isOpen());
    }

    @Test
    void theOptionsOfAComponentAreKept() {
        JpaComponent component = new JpaComponent();
        component.setCamelContext(camelContext);
        TransactionStrategy strategy = Runnable::run;
        component.setTransactionStrategy(strategy);
        component.setEntityManagerFactory(sessionFactory);

        customizer.configure("jpa", component);

        assertSame(strategy, component.getTransactionStrategy());
        // a session factory set on the component joins the transactions too
        assertNotSame(sessionFactory, component.getEntityManagerFactory());
        assertInstanceOf(TransactionAwareEntityManagerFactory.class, component.getEntityManagerFactory());
    }

    @Test
    void aStrategyRunsInTransactionsOfItsDefinition() {
        TransactionDefinition definition = TransactionDefinition.of(TransactionDefinition.Propagation.REQUIRES_NEW);
        MicronautJpaTransactionStrategy strategy = new MicronautJpaTransactionStrategy(transactionOperations, definition);
        assertSame(transactionOperations, strategy.getTransactionOperations());
        assertSame(definition, strategy.getTransactionDefinition());
        assertEquals("MicronautJpaTransactionStrategy[REQUIRES_NEW]", strategy.toString());

        transactionOperations.executeWrite(status -> {
            strategy.executeInTransaction(() -> factory.createEntityManager().persist(new Horse("Varenne")));
            status.setRollbackOnly();
            return null;
        });

        assertEquals(1L, horses());
    }

    private long horses() {
        Long count = transactionOperations.executeRead(status -> status.getConnection().createQuery(COUNT, Long.class).getSingleResult());
        return count;
    }
}
