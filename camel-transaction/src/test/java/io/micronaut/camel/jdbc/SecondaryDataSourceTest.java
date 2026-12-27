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
import io.micronaut.context.annotation.Property;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The data source that Camel gets for a secondary data source never uses the connection of another data source.
 */
@MicronautTest(transactional = false)
@Property(name = "spec.name", value = "SecondaryDataSourceTest")
@Property(name = "datasources.default.url", value = "jdbc:h2:mem:primarydb;DB_CLOSE_DELAY=-1")
@Property(name = "datasources.default.username", value = "sa")
@Property(name = "datasources.default.password", value = "")
@Property(name = "datasources.default.driver-class-name", value = "org.h2.Driver")
class SecondaryDataSourceTest {

    @Inject
    ApplicationContext applicationContext;

    @Inject
    CamelDataSourceAdapter adapter;

    @Inject
    TransactionOperations<Connection> transactionOperations;

    private HikariDataSource reports;

    @AfterEach
    void closeReports() {
        if (reports != null) {
            reports.close();
        }
    }

    @Test
    void aSecondaryDataSourceDoesNotGetTheConnectionOfTheDefaultTransaction() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:reportsdb;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        reports = new HikariDataSource(config);
        // a wrapped data source bean without connection operations of its own: Micronaut Data declares them
        // for the beans exposed as DataSource, which this one is not
        DelegatingDataSource reportsBean = new DelegatingDataSource(reports);
        applicationContext.registerSingleton(Object.class, reportsBean, Qualifiers.byName("reports"));
        DataSource camelReports = (DataSource) adapter.adapt(reportsBean);

        String database = transactionOperations.executeRead(status -> {
            try (Connection connection = camelReports.getConnection()) {
                return database(connection);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        });

        assertEquals("REPORTSDB", database);
    }

    private static String database(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("select database()")) {
            resultSet.next();
            return resultSet.getString(1);
        }
    }
}
