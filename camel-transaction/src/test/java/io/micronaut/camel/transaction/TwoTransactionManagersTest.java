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
package io.micronaut.camel.transaction;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A route without a transaction of one transaction manager only suspends the transactions of that manager.
 */
@MicronautTest(transactional = false)
@Property(name = "spec.name", value = "TwoTransactionManagersTest")
@Property(name = "datasources.default.url", value = "jdbc:h2:mem:twoManagersDefault;DB_CLOSE_DELAY=-1;INIT=CREATE TABLE IF NOT EXISTS horses(name VARCHAR(255))")
@Property(name = "datasources.default.username", value = "sa")
@Property(name = "datasources.default.password", value = "")
@Property(name = "datasources.default.driver-class-name", value = "org.h2.Driver")
@Property(name = "datasources.other.url", value = "jdbc:h2:mem:twoManagersOther;DB_CLOSE_DELAY=-1")
@Property(name = "datasources.other.username", value = "sa")
@Property(name = "datasources.other.password", value = "")
@Property(name = "datasources.other.driver-class-name", value = "org.h2.Driver")
class TwoTransactionManagersTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    @Named("default")
    DataSource dataSource;

    @BeforeEach
    void deleteHorses() throws SQLException {
        try (Connection connection = DelegatingDataSource.unwrapDataSource(dataSource).getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("delete from horses");
        }
    }

    @Test
    void mandatoryJoinsTheTransactionOfItsManagerInsideANotSupportedRouteOfAnotherManager() {
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBodyAndHeader("direct:default-outer", "Outer", "next", "direct:default-mandatory"));

        // the inner route joined the outer transaction, which the outer failure rolled back
        assertInstanceOf(IllegalStateException.class, e.getCause());
        assertEquals("Outer failure", e.getCause().getMessage());
        assertEquals(List.of(), horses());
    }

    @Test
    void requiredJoinsTheTransactionOfItsManagerInsideANotSupportedRouteOfAnotherManager() {
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBodyAndHeader("direct:default-outer", "Outer", "next", "direct:default-required"));

        // the inner route succeeded, and did not start a transaction of its own, which would have committed its insert
        assertInstanceOf(IllegalStateException.class, e.getCause());
        assertEquals("Outer failure", e.getCause().getMessage());
        assertEquals(List.of(), horses());
    }

    private List<String> horses() {
        try (Connection connection = DelegatingDataSource.unwrapDataSource(dataSource).getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("select name from horses order by name")) {
            List<String> names = new ArrayList<>();
            while (resultSet.next()) {
                names.add(resultSet.getString(1));
            }
            return names;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "TwoTransactionManagersTest")
    static class Routes extends RouteBuilder {

        private final TransactionOperations<Connection> other;

        Routes(@Named("other") TransactionOperations<Connection> other) {
            this.other = other;
        }

        @Override
        public void configure() {
            MicronautTransactionPolicy<Connection> otherNotSupported = new MicronautTransactionPolicy<>(other,
                TransactionDefinition.of(TransactionDefinition.Propagation.NOT_SUPPORTED));

            from("direct:default-outer")
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})?dataSource=#default")
                .setBody(constant("Inner"))
                .to("direct:other-not-supported")
                .throwException(new IllegalStateException("Outer failure"));

            from("direct:other-not-supported")
                .policy(otherNotSupported)
                .toD("${header.next}");

            from("direct:default-mandatory")
                .transacted("PROPAGATION_MANDATORY")
                .to("sql:insert into horses(name) values (:#${body})?dataSource=#default");

            from("direct:default-required")
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})?dataSource=#default");
        }
    }
}
