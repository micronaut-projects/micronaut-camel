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

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.type.Argument;
import io.micronaut.data.connection.ConnectionOperations;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A primary data source that is not the one named {@code default} has connection operations of its own.
 */
class PrimaryDataSourceTest {

    private static final String SESSION = "select database() || ' ' || session_id()";

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final Argument<TransactionOperations<Connection>> TRANSACTION_OPERATIONS =
        (Argument) Argument.of(TransactionOperations.class, Connection.class);

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final Argument<ConnectionOperations<Connection>> CONNECTION_OPERATIONS =
        (Argument) Argument.of(ConnectionOperations.class, Connection.class);

    @Test
    void aNamedPrimaryDataSourceDoesNotGetTheConnectionOfTheDefaultTransaction() {
        assertDefaultTransactionIsNotUsed("named");
    }

    @Test
    void anUnnamedPrimaryDataSourceDoesNotGetTheConnectionOfTheDefaultTransaction() {
        assertDefaultTransactionIsNotUsed("unnamed");
    }

    @Test
    void eachDataSourceGetsItsCurrentConnectionWithANamedPrimary() {
        assertCurrentConnectionsAreUsed("named");
    }

    @Test
    void eachDataSourceGetsItsCurrentConnectionWithAnUnnamedPrimary() {
        assertCurrentConnectionsAreUsed("unnamed");
    }

    private static void assertDefaultTransactionIsNotUsed(String primary) {
        try (ApplicationContext context = run(primary)) {
            DataSource camelReports = camelDataSource(context, "REPORTSDB");

            String database = context.getBean(TRANSACTION_OPERATIONS, Qualifiers.byName("default"))
                .executeRead(status -> query(camelReports, "select database()"));

            assertEquals("REPORTSDB", database);
        }
    }

    private static void assertCurrentConnectionsAreUsed(String primary) {
        try (ApplicationContext context = run(primary)) {
            assertCurrentConnectionIsUsed(context, "DEFAULTDB", true);
            assertCurrentConnectionIsUsed(context, "REPORTSDB", false);
        }
    }

    private static void assertCurrentConnectionIsUsed(ApplicationContext context, String database, boolean defaultDataSource) {
        DataSource camelDataSource = camelDataSource(context, database);
        // looked up by definition: a lookup of the primary one also finds the one of the default data source
        BeanDefinition<ConnectionOperations<Connection>> operations = context.getBeanDefinitions(CONNECTION_OPERATIONS).stream()
            .filter(definition -> Qualifiers.byName("default").equals(definition.getDeclaredQualifier()) == defaultDataSource)
            .findFirst()
            .orElseThrow();
        // compared with the connection of the operations, and not with the database: Micronaut may connect
        // the operations of an unnamed primary data source to the default one
        context.getBean(operations).executeRead(status -> {
            assertEquals(query(status.getConnection(), SESSION), query(camelDataSource, SESSION), database);
            return null;
        });
    }

    private static ApplicationContext run(String primary) {
        return ApplicationContext.run(Map.of(
            "spec.name", "PrimaryDataSourceTest",
            "reports", primary,
            "datasources.default.url", "jdbc:h2:mem:defaultdb;DB_CLOSE_DELAY=-1",
            "datasources.default.username", "sa",
            "datasources.default.password", "",
            "datasources.default.driver-class-name", "org.h2.Driver"));
    }

    private static DataSource camelDataSource(ApplicationContext context, String database) {
        DataSource dataSource = context.getBeansOfType(DataSource.class).stream()
            .filter(candidate -> database.equals(query(DelegatingDataSource.unwrapDataSource(candidate), "select database()")))
            .findFirst()
            .orElseThrow();
        return (DataSource) context.getBean(CamelDataSourceAdapter.class).adapt(dataSource);
    }

    private static String query(DataSource dataSource, String sql) {
        try (Connection connection = dataSource.getConnection()) {
            return query(connection, sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String query(Connection connection, String sql) {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getString(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "PrimaryDataSourceTest")
    static class DataSourceFactory {

        @Singleton
        @Primary
        @Named("reports")
        @Bean(preDestroy = "close")
        @Requires(property = "reports", value = "named")
        HikariDataSource named() {
            return reports();
        }

        @Singleton
        @Primary
        @Bean(preDestroy = "close")
        @Requires(property = "reports", value = "unnamed")
        HikariDataSource unnamed() {
            return reports();
        }

        private static HikariDataSource reports() {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl("jdbc:h2:mem:reportsdb;DB_CLOSE_DELAY=-1");
            config.setUsername("sa");
            config.setPassword("");
            return new HikariDataSource(config);
        }
    }
}
