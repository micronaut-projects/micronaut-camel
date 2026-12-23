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

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The {@code jpa} component uses the transaction manager and the session factory of another data source.
 */
@MicronautTest(transactional = false)
@Property(name = "spec.name", value = "OtherTransactionManagerTest")
@Property(name = "datasources.default.url", value = "jdbc:h2:mem:camelJpaDefault;DB_CLOSE_DELAY=-1")
@Property(name = "datasources.default.username", value = "sa")
@Property(name = "datasources.default.password", value = "")
@Property(name = "datasources.default.driver-class-name", value = "org.h2.Driver")
@Property(name = "datasources.orders.url", value = "jdbc:h2:mem:camelJpaOrders;DB_CLOSE_DELAY=-1")
@Property(name = "datasources.orders.username", value = "sa")
@Property(name = "datasources.orders.password", value = "")
@Property(name = "datasources.orders.driver-class-name", value = "org.h2.Driver")
@Property(name = "jpa.default.entity-scan.packages", value = "io.micronaut.camel.jpa")
@Property(name = "jpa.default.properties.hibernate.hbm2ddl.auto", value = "create")
@Property(name = "jpa.orders.entity-scan.packages", value = "io.micronaut.camel.jpa")
@Property(name = "jpa.orders.properties.hibernate.hbm2ddl.auto", value = "create")
@Property(name = "camel.component.jpa.transaction-strategy", value = "#bean:ordersTransactionStrategy")
@Property(name = "camel.component.jpa.entity-manager-factory", value = "#orders")
class OtherTransactionManagerTest {

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    TransactionOperations<Session> defaultOperations;

    @Inject
    @Named("orders")
    TransactionOperations<Session> ordersOperations;

    @BeforeEach
    void deleteAll() {
        for (TransactionOperations<Session> operations : List.of(defaultOperations, ordersOperations)) {
            operations.executeWrite(status -> status.getConnection().createMutationQuery("delete from Horse").executeUpdate());
        }
    }

    @Test
    void endpointsUseTheOtherDatabase() {
        producerTemplate.sendBody("direct:save", new Horse("Varenne"));

        assertEquals(List.of("Varenne"), names(ordersOperations));
        assertEquals(List.of(), names(defaultOperations));
    }

    @Test
    void endpointsJoinTheTransactionsOfTheOtherManager() {
        ordersOperations.executeWrite(status -> {
            producerTemplate.sendBody("direct:save", new Horse("Seabiscuit"));
            // the entity is in the session of the transaction
            assertEquals(1L, status.getConnection().createSelectionQuery("select count(h) from Horse h", Long.class).getSingleResult());
            status.setRollbackOnly();
            return null;
        });

        assertEquals(List.of(), names(ordersOperations));
    }

    private static List<String> names(TransactionOperations<Session> operations) {
        return operations.executeRead(status ->
            status.getConnection().createSelectionQuery("select h.name from Horse h", String.class).getResultList());
    }

    @Factory
    @Requires(property = "spec.name", value = "OtherTransactionManagerTest")
    static class Strategies {

        @Singleton
        @Named("ordersTransactionStrategy")
        MicronautJpaTransactionStrategy ordersTransactionStrategy(@Named("orders") TransactionOperations<Session> transactionOperations) {
            return new MicronautJpaTransactionStrategy(transactionOperations);
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "OtherTransactionManagerTest")
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            from("direct:save")
                .to("jpa:" + Horse.class.getName());
        }
    }
}
