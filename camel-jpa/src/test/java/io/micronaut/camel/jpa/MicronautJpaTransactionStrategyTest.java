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
import io.micronaut.context.annotation.Requires;
import io.micronaut.data.connection.ConnectionOperations;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.jpa.JpaComponent;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code jpa} component runs in native Micronaut Hibernate transactions, without Spring.
 */
@MicronautTest(transactional = false)
@Property(name = "spec.name", value = "MicronautJpaTransactionStrategyTest")
@Property(name = "datasources.default.url", value = "jdbc:h2:mem:camelJpa;DB_CLOSE_DELAY=-1")
@Property(name = "datasources.default.username", value = "sa")
@Property(name = "datasources.default.password", value = "")
@Property(name = "datasources.default.driver-class-name", value = "org.h2.Driver")
@Property(name = "jpa.default.entity-scan.packages", value = "io.micronaut.camel.jpa")
@Property(name = "jpa.default.properties.hibernate.hbm2ddl.auto", value = "create")
class MicronautJpaTransactionStrategyTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    TransactionOperations<Session> transactionOperations;

    @Inject
    ConnectionOperations<Session> connectionOperations;

    @Inject
    DataSource dataSource;

    @BeforeEach
    void deleteAll() {
        execute("delete from horse");
        execute("delete from delivery");
        Routes.processed.clear();
    }

    @Test
    void componentRunsInMicronautTransactions() {
        JpaComponent component = camelContext.getComponent("jpa", JpaComponent.class);

        assertInstanceOf(MicronautJpaTransactionStrategy.class, component.getTransactionStrategy());
        assertTrue(TransactionAwareEntityManagerFactory.isTransactionAware(component.getEntityManagerFactory()));
    }

    @Test
    void producerCommitsOutsideTransactions() {
        producerTemplate.sendBody("direct:save", new Horse("Varenne"));

        assertEquals(List.of("Varenne"), names("horse"));
    }

    @Test
    void transactedRouteCommits() {
        producerTemplate.sendBody("direct:transacted-save", new Horse("Varenne"));

        assertEquals(List.of("Varenne"), names("horse"));
    }

    @Test
    void transactedRouteRollsBackOnException() {
        assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBodyAndHeader("direct:transacted-save", new Horse("Seabiscuit"), "fail", true));

        assertEquals(List.of(), names("horse"));
    }

    @Test
    void entityManagersAreJoinedOnlyToActualTransactions() {
        EntityManagerFactory factory = camelContext.getComponent("jpa", JpaComponent.class).getEntityManagerFactory();

        // a Micronaut connection scope has a session, without a transaction
        connectionOperations.executeRead(status -> {
            EntityManager entityManager = factory.createEntityManager();
            assertFalse(entityManager.isJoinedToTransaction());
            return null;
        });
        transactionOperations.executeRead(status -> {
            EntityManager entityManager = factory.createEntityManager();
            assertTrue(entityManager.isJoinedToTransaction());
            return null;
        });
    }

    @Test
    void producerJoinsTheMicronautTransactionOfTheCaller() {
        transactionOperations.executeWrite(status -> {
            producerTemplate.sendBody("direct:save", new Horse("Seabiscuit"));
            // the entity is in the session of the transaction
            EntityManager entityManager = status.getConnection();
            assertEquals(1L, entityManager.createQuery("select count(h) from Horse h", Long.class).getSingleResult());
            status.setRollbackOnly();
            return null;
        });

        assertEquals(List.of(), names("horse"));
    }

    @Test
    void producerCommitsWithTheMicronautTransactionOfTheCaller() {
        transactionOperations.executeWrite(status -> {
            producerTemplate.sendBody("direct:save", new Horse("Varenne"));
            assertEquals(List.of(), names("horse"));
            return null;
        });

        assertEquals(List.of("Varenne"), names("horse"));
    }

    @Test
    void consumerCommitsWithTheTransactedRoute() throws Exception {
        transactionOperations.executeWrite(status -> {
            status.getConnection().persist(new Delivery("Varenne"));
            return null;
        });

        camelContext.getRouteController().startRoute(Routes.CONSUMER);
        try {
            await(() -> names("horse").equals(List.of("Varenne")));
            await(() -> names("delivery").isEmpty());
        } finally {
            camelContext.getRouteController().stopRoute(Routes.CONSUMER);
        }
    }

    @Test
    void consumerRollsBackWithTheTransactedRoute() throws Exception {
        transactionOperations.executeWrite(status -> {
            status.getConnection().persist(new Delivery("fail-Seabiscuit"));
            return null;
        });

        camelContext.getRouteController().startRoute(Routes.CONSUMER);
        try {
            await(() -> !Routes.processed.isEmpty());
        } finally {
            camelContext.getRouteController().stopRoute(Routes.CONSUMER);
        }

        // the delivery is not consumed, and the horse that the route saved is rolled back
        assertEquals(List.of("fail-Seabiscuit"), names("delivery"));
        assertEquals(List.of(), names("horse"));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Condition not met in time");
            }
            Thread.sleep(20);
        }
    }

    private List<String> names(String table) {
        try (Connection connection = DelegatingDataSource.unwrapDataSource(dataSource).getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("select name from " + table + " order by name")) {
            List<String> names = new CopyOnWriteArrayList<>();
            while (resultSet.next()) {
                names.add(resultSet.getString(1));
            }
            return List.copyOf(names);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private void execute(String sql) {
        try (Connection connection = DelegatingDataSource.unwrapDataSource(dataSource).getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautJpaTransactionStrategyTest")
    static class Routes extends RouteBuilder {

        static final String CONSUMER = "deliveries";

        static final List<String> processed = new CopyOnWriteArrayList<>();

        @Override
        public void configure() {
            from("direct:save")
                .to("jpa:" + Horse.class.getName());

            from("direct:transacted-save")
                .transacted()
                .to("jpa:" + Horse.class.getName())
                .filter(header("fail"))
                    .throwException(new IllegalStateException("Forced failure"));

            // consumes each delivery in a transaction, which the route joins
            from("jpa:" + Delivery.class.getName() + "?transacted=true&initialDelay=0&delay=50")
                .routeId(CONSUMER)
                .autoStartup(false)
                .transacted()
                .process(exchange -> {
                    Delivery delivery = exchange.getMessage().getBody(Delivery.class);
                    exchange.getMessage().setBody(new Horse(delivery.getName()));
                })
                .to("jpa:" + Horse.class.getName())
                .process(exchange -> {
                    String name = exchange.getMessage().getBody(Horse.class).getName();
                    processed.add(name);
                    if (name.startsWith("fail")) {
                        throw new IllegalStateException("Forced failure of " + name);
                    }
                });
        }
    }
}
