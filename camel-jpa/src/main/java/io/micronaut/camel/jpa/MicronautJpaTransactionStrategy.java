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

import io.micronaut.transaction.TransactionCallback;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionOperations;
import org.apache.camel.component.jpa.TransactionStrategy;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * A {@link TransactionStrategy} of the Camel {@code jpa} component that runs its operations in Micronaut
 * transactions, so that they join the current Micronaut transaction, for example of a transacted route
 * or a {@code @Transactional} method, and roll back with it.
 *
 * <p>Micronaut Camel sets it on the {@code jpa} component when Micronaut runs Hibernate transactions,
 * with the Hibernate transaction manager of Micronaut Data. Declare one to use another transaction
 * manager or definition:</p>
 *
 * <pre>{@code
 * camel.component.jpa.transaction-strategy=#bean:ordersTransactionStrategy
 * }</pre>
 *
 * <p>The entity managers of the component must be those of the Micronaut transactions, which the
 * {@code EntityManagerFactory} that Micronaut Camel gives the component returns. For the transaction
 * manager of another data source, set the entity manager factory of that data source too:</p>
 *
 * <pre>{@code
 * camel.component.jpa.entity-manager-factory=#orders
 * }</pre>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public final class MicronautJpaTransactionStrategy implements TransactionStrategy {

    private final TransactionOperations<?> transactionOperations;
    private final TransactionDefinition transactionDefinition;

    /**
     * Creates a strategy that joins the current transaction, or starts one.
     *
     * @param transactionOperations The transaction operations
     */
    public MicronautJpaTransactionStrategy(TransactionOperations<?> transactionOperations) {
        this(transactionOperations, TransactionDefinition.DEFAULT);
    }

    /**
     * @param transactionOperations The transaction operations
     * @param transactionDefinition The definition of the transactions
     */
    public MicronautJpaTransactionStrategy(TransactionOperations<?> transactionOperations,
                                           TransactionDefinition transactionDefinition) {
        this.transactionOperations = Objects.requireNonNull(transactionOperations, "transactionOperations");
        this.transactionDefinition = Objects.requireNonNull(transactionDefinition, "transactionDefinition");
    }

    /**
     * @return The transaction operations
     */
    @SuppressWarnings("java:S1452") // a strategy is for the transactions of any type of connection
    public TransactionOperations<?> getTransactionOperations() {
        return transactionOperations;
    }

    /**
     * @return The definition of the transactions
     */
    public TransactionDefinition getTransactionDefinition() {
        return transactionDefinition;
    }

    @Override
    public void executeInTransaction(Runnable runnable) {
        execute(transactionOperations, runnable);
    }

    private <C> void execute(TransactionOperations<C> operations, Runnable runnable) {
        operations.execute(transactionDefinition, (TransactionCallback<C, @Nullable Object>) status -> {
            runnable.run();
            return null;
        });
    }

    @Override
    public String toString() {
        return "MicronautJpaTransactionStrategy[" + transactionDefinition.getPropagationBehavior() + "]";
    }
}
