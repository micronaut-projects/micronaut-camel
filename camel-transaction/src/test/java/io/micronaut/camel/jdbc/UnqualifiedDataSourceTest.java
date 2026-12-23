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
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.data.connection.ConnectionOperations;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.sql.SqlComponent;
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

/**
 * The data source that Camel gets for a {@code DataSource} bean without a name, rather than one configured under
 * {@code datasources}, uses the connection of the current Micronaut connection or transaction.
 */
@MicronautTest(transactional = false)
@Property(name = "spec.name", value = "UnqualifiedDataSourceTest")
class UnqualifiedDataSourceTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    DataSource dataSource;

    @Inject
    ConnectionOperations<Connection> connectionOperations;

    @BeforeEach
    void deleteHorses() throws SQLException {
        try (Connection connection = DelegatingDataSource.unwrapDataSource(dataSource).getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("delete from horses");
        }
    }

    @Test
    void camelUsesTheCurrentConnection() {
        DataSource camelDataSource = camelContext.getComponent("sql", SqlComponent.class).getDataSource();

        connectionOperations.executeWrite(status -> {
            try (Connection camelConnection = camelDataSource.getConnection()) {
                assertEquals(sessionId(status.getConnection()), sessionId(camelConnection));
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
    }

    @Test
    void camelStatementsRollBackWithTheCurrentConnection() {
        connectionOperations.executeWrite(status -> {
            Connection connection = status.getConnection();
            try {
                connection.setAutoCommit(false);
                producerTemplate.sendBody("direct:unqualified", "Seabiscuit");
                connection.rollback();
                connection.setAutoCommit(true);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });

        assertEquals(List.of(), horses());
    }


    @Test
    void camelStatementsWorkWithoutAConnection() {
        producerTemplate.sendBody("direct:unqualified", "Varenne");

        assertEquals(List.of("Varenne"), horses());
    }

    private static int sessionId(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("select session_id()")) {
            resultSet.next();
            return resultSet.getInt(1);
        }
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

    @Factory
    @Requires(property = "spec.name", value = "UnqualifiedDataSourceTest")
    static class DataSourceFactory {

        @Singleton
        @Bean(preDestroy = "close")
        HikariDataSource dataSource() {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl("jdbc:h2:mem:unqualified;DB_CLOSE_DELAY=-1;INIT=CREATE TABLE IF NOT EXISTS horses(name VARCHAR(255))");
            config.setUsername("sa");
            config.setPassword("");
            return new HikariDataSource(config);
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "UnqualifiedDataSourceTest")
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            from("direct:unqualified")
                .to("sql:insert into horses(name) values (:#${body})");
        }
    }
}
