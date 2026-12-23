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

import io.micronaut.camel.registry.CamelInternal;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Parameter;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.core.annotation.Internal;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * The handle that Camel gets for the connection of the current Micronaut transaction or connection.
 *
 * <p>Closing it only closes the handle and the statements created with it, as the transaction closes its
 * connection once it completes, and unwrapping it to {@link Connection} returns the handle rather than the connection of the transaction.
 * {@link CurrentConnectionInterceptor} implements the other methods, which delegate to the connection.</p>
 *
 * <p>The {@code Connection} bean of Micronaut Data also delegates to the current connection, but there is
 * one for each data source, which cannot be closed, and none for a primary data source that is next to
 * the {@code default} one.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Prototype
@Bean(typed = CurrentConnection.class)
@CamelInternal
@CurrentConnectionAdvice
@Internal
abstract class CurrentConnection implements Connection {

    private final Connection connection;
    private final List<Statement> statements = new ArrayList<>();
    private volatile boolean closed;

    /**
     * @param connection The connection of the current transaction or connection
     */
    CurrentConnection(@Parameter Connection connection) {
        this.connection = connection;
    }

    /**
     * @return The connection to delegate to
     * @throws SQLException If the handle is closed
     */
    final Connection openConnection() throws SQLException {
        if (closed) {
            throw alreadyClosed();
        }
        return connection;
    }

    /**
     * Remembers a statement created with this handle, to close it with the handle.
     *
     * @param statement The statement
     * @throws SQLException If the handle was closed while the statement was created, which closes the statement
     */
    final void addStatement(Statement statement) throws SQLException {
        synchronized (statements) {
            if (!closed) {
                // a handle that is used for long only keeps the statements that are still open
                statements.removeIf(CurrentConnection::isClosed);
                statements.add(statement);
                return;
            }
        }
        statement.close();
        throw alreadyClosed();
    }

    private static SQLException alreadyClosed() {
        return new SQLException("Connection handle already closed");
    }

    private static boolean isClosed(Statement statement) {
        try {
            return statement.isClosed();
        } catch (SQLException _) {
            return false;
        }
    }

    @Override
    public void close() throws SQLException {
        List<Statement> open;
        synchronized (statements) {
            closed = true;
            open = List.copyOf(statements);
            statements.clear();
        }
        SQLException failure = null;
        for (Statement statement : open) {
            try {
                statement.close();
            } catch (SQLException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public boolean isClosed() throws SQLException {
        return closed || connection.isClosed();
    }

    @Override
    public <T> T unwrap(Class<T> type) throws SQLException {
        return type.isInstance(this) ? type.cast(this) : openConnection().unwrap(type);
    }

    @Override
    public boolean isWrapperFor(Class<?> type) throws SQLException {
        return type.isInstance(this) || openConnection().isWrapperFor(type);
    }

    @Override
    public String toString() {
        return "Current connection [" + connection + "]";
    }
}
