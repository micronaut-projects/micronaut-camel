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

import io.micronaut.core.annotation.Internal;
import io.micronaut.data.connection.ConnectionOperations;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import org.jspecify.annotations.Nullable;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * A {@link DataSource} for Camel that returns the connection of the current Micronaut transaction
 * or connection when there is one, and a new connection from the target data source otherwise.
 *
 * <p>The current connection is the {@code Connection} bean that Micronaut Data declares for the data
 * source. Closing it does nothing, as the transaction closes the connection once it completes.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class TransactionAwareDataSource extends DelegatingDataSource {

    private final Supplier<Optional<CurrentConnection>> currentConnectionSupplier;
    private final AtomicReference<@Nullable CurrentConnection> currentConnection = new AtomicReference<>();

    /**
     * @param targetDataSource          The data source that opens new connections
     * @param currentConnectionSupplier Finds the current connection of the data source
     */
    TransactionAwareDataSource(DataSource targetDataSource,
                               Supplier<Optional<CurrentConnection>> currentConnectionSupplier) {
        super(targetDataSource);
        this.currentConnectionSupplier = currentConnectionSupplier;
    }

    @Override
    public Connection getConnection() throws SQLException {
        CurrentConnection current = currentConnection();
        if (current != null && current.operations().findConnectionStatus().isPresent()) {
            return current.connection().get();
        }
        return getTargetDataSource().getConnection();
    }

    /**
     * Finds the connection beans once they exist, without remembering that they are missing, as
     * a lookup made while the application starts may miss them.
     *
     * @return The current connection of the data source, if Micronaut Data declares one
     */
    private @Nullable CurrentConnection currentConnection() {
        CurrentConnection current = currentConnection.get();
        if (current == null) {
            current = currentConnectionSupplier.get().orElse(null);
            currentConnection.set(current);
        }
        return current;
    }

    @Override
    public String toString() {
        return "TransactionAwareDataSource[" + getTargetDataSource() + "]";
    }

    /**
     * The current connection of a data source bean.
     *
     * @param operations Knows whether there is a current connection
     * @param connection Gets the connection bean of Micronaut Data, which delegates to the current
     *                   connection and ignores {@link Connection#close()}
     */
    record CurrentConnection(ConnectionOperations<Connection> operations, Supplier<? extends Connection> connection) {
    }
}
