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
import io.micronaut.data.connection.ConnectionStatus;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import org.jspecify.annotations.Nullable;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * A {@link DataSource} for Camel that returns the connection of the current Micronaut transaction
 * or connection when there is one, and a new connection from the target data source otherwise.
 *
 * <p>Closing the connection of a transaction does nothing but close the handle that Camel got, as the
 * transaction closes the connection once it completes.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class TransactionAwareDataSource extends DelegatingDataSource {

    private final Supplier<Optional<ConnectionOperations<Connection>>> connectionOperationsSupplier;
    private final UnaryOperator<Connection> handles;
    private final AtomicReference<@Nullable ConnectionOperations<Connection>> connectionOperations = new AtomicReference<>();

    /**
     * @param targetDataSource             The data source that opens new connections
     * @param connectionOperationsSupplier Finds the connection operations of the data source
     * @param handles                      Creates a {@link CurrentConnection} for the current connection
     */
    TransactionAwareDataSource(DataSource targetDataSource,
                               Supplier<Optional<ConnectionOperations<Connection>>> connectionOperationsSupplier,
                               UnaryOperator<Connection> handles) {
        super(targetDataSource);
        this.connectionOperationsSupplier = connectionOperationsSupplier;
        this.handles = handles;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Optional<ConnectionStatus<Connection>> status = connectionOperations().flatMap(ConnectionOperations::findConnectionStatus);
        if (status.isPresent()) {
            return handles.apply(status.get().getConnection());
        }
        return getTargetDataSource().getConnection();
    }

    /**
     * Finds the connection operations once they exist, without remembering that they are missing, as
     * a lookup made while the application starts may miss them.
     *
     * @return The connection operations of the data source, if any
     */
    private Optional<ConnectionOperations<Connection>> connectionOperations() {
        ConnectionOperations<Connection> operations = connectionOperations.get();
        if (operations == null) {
            operations = connectionOperationsSupplier.get().orElse(null);
            connectionOperations.set(operations);
        }
        return Optional.ofNullable(operations);
    }

    @Override
    public String toString() {
        return "TransactionAwareDataSource[" + getTargetDataSource() + "]";
    }
}
