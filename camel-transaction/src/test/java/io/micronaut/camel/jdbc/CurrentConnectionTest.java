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

import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Property;
import io.micronaut.data.connection.jdbc.advice.ContextualConnection;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Inject;
import org.h2.jdbc.JdbcConnection;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The handle that Camel gets for the connection of the current transaction.
 */
@MicronautTest(transactional = false)
@Property(name = "datasources.default.url", value = "jdbc:h2:mem:connectionHandle;DB_CLOSE_DELAY=-1")
@Property(name = "datasources.default.username", value = "sa")
@Property(name = "datasources.default.password", value = "")
@Property(name = "datasources.default.driver-class-name", value = "org.h2.Driver")
class CurrentConnectionTest {

    @Inject
    BeanContext beanContext;

    @Inject
    DataSource dataSource;

    @Inject
    CamelDataSourceAdapter adapter;

    @Inject
    TransactionOperations<Connection> transactionOperations;

    @Test
    void aHandleHasItsOwnIdentity() {
        inTransaction((current, camelDataSource) -> {
            Connection connection = camelDataSource.getConnection();
            Connection other = camelDataSource.getConnection();

            assertEquals(connection, connection);
            assertNotEquals(connection, other);
            assertEquals(connection.hashCode(), connection.hashCode());
            assertTrue(connection.toString().startsWith("Current connection ["), connection.toString());

            // closing a handle leaves the others, and the transaction, open
            connection.close();
            assertTrue(connection.isClosed());
            assertFalse(other.isClosed());
            assertFalse(current.isClosed());
        });
    }

    @Test
    void aHandleUnwrapsToTheConnectionOfTheDriver() {
        inTransaction((current, camelDataSource) -> {
            Connection connection = camelDataSource.getConnection();

            assertTrue(connection.isWrapperFor(JdbcConnection.class));
            assertSame(current.unwrap(JdbcConnection.class), connection.unwrap(JdbcConnection.class));
            assertFalse(connection.isWrapperFor(List.class));
        });
    }

    @Test
    void exceptionsOfTheConnectionAreThrownAsTheyAre() {
        inTransaction((current, camelDataSource) -> {
            Connection connection = camelDataSource.getConnection();

            assertThrows(SQLException.class, () -> connection.prepareStatement("not a statement"));
        });
    }

    @Test
    void aClosedHandleDoesNotReachALaterTransaction() {
        List<Connection> handles = new ArrayList<>();
        inTransaction((current, camelDataSource) -> {
            try (Connection connection = camelDataSource.getConnection()) {
                handles.add(connection);
            }
        });

        inTransaction((current, camelDataSource) -> {
            assertFalse(camelDataSource.getConnection().isClosed());
            assertThrows(SQLException.class, handles.getFirst()::createStatement);
        });
    }

    @Test
    void closingAHandleClosesItsStatements() {
        inTransaction((current, camelDataSource) -> {
            Connection connection = camelDataSource.getConnection();
            Statement closed = connection.createStatement();
            closed.close();
            Statement statement = connection.createStatement();
            PreparedStatement prepared = connection.prepareStatement("select 1");
            try (Statement other = camelDataSource.getConnection().createStatement()) {

                connection.close();

                assertTrue(statement.isClosed());
                assertThrows(SQLException.class, () -> statement.execute("select 1"));
                assertThrows(SQLException.class, prepared::executeQuery);
                // the one of another handle of the same transaction
                assertTrue(other.execute("select 1"));
            }
        });
    }

    @Test
    void aStatementCreatedWhileTheHandleClosesIsClosed() {
        inTransaction((current, camelDataSource) -> {
            CurrentConnection connection = assertInstanceOf(CurrentConnection.class, camelDataSource.getConnection());
            // another thread closes the handle after its connection created the statement
            Statement late = current.createStatement();
            connection.close();

            assertThrows(SQLException.class, () -> connection.addStatement(late));

            assertTrue(late.isClosed());
            assertFalse(current.isClosed());
        });
    }

    @Test
    void theHandleIsNotAConnectionBean() {
        // the one of Micronaut Data is injected
        assertInstanceOf(ContextualConnection.class, beanContext.getBean(Connection.class));
        assertEquals(1, beanContext.getBeansOfType(Connection.class).size());
    }

    @Test
    void anAdaptedDataSourceIsKept() {
        Object adapted = adapter.adapt(dataSource);

        assertSame(adapted, adapter.adapt(dataSource));
        assertSame(adapted, adapter.adapt(adapted));
        assertTrue(adapted.toString().startsWith("TransactionAwareDataSource["), adapted.toString());
        assertEquals("not a data source", adapter.adapt("not a data source"));
    }

    private void inTransaction(ConnectionTest test) {
        DataSource camelDataSource = (DataSource) adapter.adapt(dataSource);
        transactionOperations.executeRead(status -> {
            try {
                test.run(status.getConnection(), camelDataSource);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
    }

    @FunctionalInterface
    interface ConnectionTest {

        void run(Connection current, DataSource camelDataSource) throws SQLException;
    }
}
