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

import io.micronaut.core.annotation.Internal;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.exceptions.IllegalTransactionStateException;
import io.micronaut.transaction.support.DefaultTransactionDefinition;
import org.apache.camel.AsyncCallback;
import org.apache.camel.CamelContext;
import org.apache.camel.DelegateProcessor;
import org.apache.camel.Exchange;
import org.apache.camel.LoggingLevel;
import org.apache.camel.Predicate;
import org.apache.camel.Processor;
import org.apache.camel.SafeCopyProperty;
import org.apache.camel.processor.errorhandler.RedeliveryErrorHandler;
import org.apache.camel.processor.errorhandler.RedeliveryPolicy;
import org.apache.camel.spi.CamelLogger;
import org.apache.camel.spi.ErrorHandler;
import org.apache.camel.spi.UnitOfWork;
import org.apache.camel.support.AsyncProcessorSupport;
import org.apache.camel.support.ExchangeHelper;
import org.apache.camel.util.ObjectHelper;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

import java.io.Serial;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;

/**
 * The error handler of a transacted route, which processes the exchange in a Micronaut transaction
 * and rolls the transaction back when the exchange fails or is marked for rollback.
 *
 * <p>Redeliveries happen in the transaction, so the exchange is processed synchronously, on the
 * thread that holds the transaction.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
@SuppressWarnings("java:S110") // Camel's error handlers have this hierarchy
final class MicronautTransactionErrorHandler extends RedeliveryErrorHandler {

    private static final Logger LOG = LoggerFactory.getLogger(MicronautTransactionErrorHandler.class);
    private static final int MAX_DELEGATE_DEPTH = 5;

    private final MicronautTransactionPolicy<?> transactionPolicy;
    private final String transactionKey;
    private final LoggingLevel rollbackLoggingLevel;
    private final Set<Exchange> inflightTransactedExchanges = ConcurrentHashMap.newKeySet();
    // preparingShutdown is also set by a graceful shutdown, which lets in-flight exchanges complete
    private volatile boolean forcedShutdown;
    // the error handler of transacted(), rather than of a processor inside it
    private boolean transactionBoundary;

    @SuppressWarnings("java:S107") // mirrors the constructor of RedeliveryErrorHandler
    MicronautTransactionErrorHandler(CamelContext camelContext, Processor output, CamelLogger logger,
                                     @Nullable Processor redeliveryProcessor, RedeliveryPolicy redeliveryPolicy,
                                     MicronautTransactionPolicy<?> transactionPolicy, @Nullable Predicate retryWhile,
                                     @Nullable ScheduledExecutorService executorService,
                                     LoggingLevel rollbackLoggingLevel, @Nullable Processor onExceptionOccurredProcessor) {
        super(camelContext, output, logger, redeliveryProcessor, redeliveryPolicy, null, null, false, false, false,
            retryWhile, executorService, null, onExceptionOccurredProcessor);
        this.transactionPolicy = transactionPolicy;
        this.rollbackLoggingLevel = rollbackLoggingLevel;
        this.transactionKey = ObjectHelper.getIdentityHashCode(transactionPolicy);
    }

    @Override
    public ErrorHandler clone(Processor output) {
        MicronautTransactionErrorHandler answer = new MicronautTransactionErrorHandler(
            camelContext, output, logger, redeliveryProcessor, redeliveryPolicy, transactionPolicy, retryWhilePolicy,
            executorService, rollbackLoggingLevel, onExceptionProcessor);
        answer.transactionBoundary = transactionBoundary;
        // a shallow copy is fine, as the policies are not changed
        if (exceptionPolicies != null) {
            answer.exceptionPolicies = exceptionPolicies;
        }
        return answer;
    }

    /**
     * Marks this error handler as the one of {@code transacted()}, which starts or joins a
     * transaction of its policy, rather than the one of a processor inside it.
     */
    void markTransactionBoundary() {
        transactionBoundary = true;
    }

    @Override
    public boolean supportTransacted() {
        return true;
    }

    @Override
    public void process(Exchange exchange) {
        if (joinsCurrentTransaction(exchange)) {
            processByErrorHandler(exchange);
        } else {
            processInTransaction(exchange);
        }
    }

    /**
     * Whether the exchange is processed in the transaction scope it is already in, rather than in a
     * transaction of the policy.
     *
     * <p>The error handler of {@code transacted()} is the transaction boundary. The channel of
     * {@code transacted()} is wrapped in an error handler of the same policy, as are the processors
     * of a route whose error handler is a {@code MicronautTransactionErrorHandlerDefinition}. These
     * only handle errors when they wrap the boundary or are inside the scope of their policy. A
     * boundary joins the current scope only when it is a scope of the same policy and the
     * propagation joins transactions: a {@code NESTED} or {@code REQUIRES_NEW} boundary always starts
     * its savepoint or transaction, and a boundary inside the scope of another policy, for example a
     * {@code REQUIRED} route called by a {@code NOT_SUPPORTED} one, goes through the transaction
     * manager.</p>
     *
     * @param exchange The exchange
     * @return Whether the exchange is processed in the current transaction scope
     */
    private boolean joinsCurrentTransaction(Exchange exchange) {
        if (!transactionBoundary && wrapsTransactionBoundary()) {
            // the boundary starts or joins the transaction
            return true;
        }
        UnitOfWork unitOfWork = exchange.getUnitOfWork();
        if (unitOfWork == null || !unitOfWork.isTransactedBy(transactionKey)
            || !transactionKey.equals(TransactionScopes.current(exchange))) {
            return false;
        }
        if (!transactionBoundary) {
            return true;
        }
        return switch (transactionPolicy.getTransactionDefinition().getPropagationBehavior()) {
            case REQUIRED, SUPPORTS, MANDATORY -> true;
            default -> false;
        };
    }

    /**
     * @return Whether the output of this error handler is the transaction boundary of its policy
     */
    private boolean wrapsTransactionBoundary() {
        Processor processor = getOutput();
        // the boundary is wrapped in the WrapProcessor of transacted(), and maybe in interceptors
        for (int depth = 0; depth < MAX_DELEGATE_DEPTH && processor != null; depth++) {
            if (processor instanceof MicronautTransactionErrorHandler errorHandler) {
                return errorHandler.transactionBoundary && errorHandler.transactionKey.equals(transactionKey);
            }
            processor = processor instanceof DelegateProcessor delegate ? delegate.getProcessor() : null;
        }
        return false;
    }

    @Override
    @SuppressWarnings("java:S1181") // an error must complete the exchange too, or the caller waits for it forever
    public boolean process(Exchange exchange, AsyncCallback callback) {
        // a transaction is bound to the thread, so the exchange is processed synchronously
        try {
            process(exchange);
        } catch (Throwable e) {
            exchange.setException(e);
        } finally {
            callback.done(true);
        }
        return true;
    }

    @Override
    public void prepareShutdown(boolean suspendOnly, boolean forced) {
        if (suspendOnly) {
            return;
        }
        super.prepareShutdown(suspendOnly, forced);
        if (forced) {
            forcedShutdown = true;
            // roll back in-flight transactions before the connection pools are closed
            for (Exchange exchange : inflightTransactedExchanges) {
                LOG.debug("Marking in-flight transacted exchange for rollback due to forced shutdown: {}", exchange.getExchangeId());
                exchange.setRollbackOnly(true);
            }
        }
    }

    @Override
    protected void doStart() throws Exception {
        forcedShutdown = false;
        super.doStart();
    }

    @Override
    protected void doResume() throws Exception {
        forcedShutdown = false;
        super.doResume();
    }

    @Override
    public String toString() {
        if (output == null) {
            return "";
        }
        return "MicronautTransactionErrorHandler:" + transactionPolicy.getTransactionDefinition().getPropagationBehavior() + "[" + getOutput() + "]";
    }

    @SuppressWarnings("java:S1181") // an error of the transaction manager fails the exchange, and must end the scope
    private void processInTransaction(Exchange exchange) {
        String redelivered = Boolean.toString(exchange.isExternalRedelivered());
        String ids = ExchangeHelper.logIds(exchange);
        UnitOfWork unitOfWork = exchange.getUnitOfWork();
        // an outer scope of the same policy keeps its key, which only the scope that added it removes
        boolean beganTransactedBy = unitOfWork != null && !unitOfWork.isTransactedBy(transactionKey);
        TransactionScopes scopes = TransactionScopes.of(exchange);
        Object manager = transactionPolicy.getTransactionOperations();
        boolean withoutTransaction = scopes.isWithoutTransaction(manager) || isMicronautScopeWithoutTransaction();
        scopes.push(transactionKey, manager,
            hasTransaction(transactionPolicy.getTransactionDefinition().getPropagationBehavior(), withoutTransaction, scopes, manager));
        // the exception thrown to make the transaction manager roll back, rather than one of the manager
        Throwable[] rollbackCause = new Throwable[1];
        // a failure of the transaction manager, which a rollback of only this transaction must not hide
        Throwable managerFailure = null;
        try {
            TransactionDefinition definition = transactionDefinition(withoutTransaction);
            if (beganTransactedBy) {
                unitOfWork.beginTransactedBy(transactionKey);
            }
            inflightTransactedExchanges.add(exchange);
            LOG.debug("Transaction begin ({}) redelivered({}) for {}", transactionKey, redelivered, ids);
            processInTransactionTemplate(exchange, definition, rollbackCause);
            logTransactionCommit(redelivered, ids);
        } catch (Throwable e) {
            if (e != rollbackCause[0]) {
                managerFailure = e;
            }
            if (e instanceof TransactionRollbackException && e == rollbackCause[0]) {
                // only thrown to roll the transaction back
                logTransactionRollback(redelivered, ids, null, true);
            } else {
                exchange.setException(e);
                logTransactionRollback(redelivered, ids, e, false);
            }
        } finally {
            inflightTransactedExchanges.remove(exchange);
            scopes.pop();
            if (beganTransactedBy) {
                unitOfWork.endTransactedBy(transactionKey);
            }
        }

        // a rollback of only this transaction must not affect outer transactions
        boolean onlyLast = exchange.isRollbackOnlyLast();
        exchange.setRollbackOnlyLast(false);
        if (onlyLast && managerFailure == null) {
            LOG.debug("Transaction rollback ({}) redelivered({}) for {} due exchange was marked for rollbackOnlyLast",
                transactionKey, redelivered, ids, exchange.getException());
            exchange.setException(null);
        }
    }

    /**
     * The definition of the transaction to run the exchange in.
     *
     * <p>Micronaut Data joins the scope of a {@code NOT_SUPPORTED} or {@code NEVER} transaction,
     * which has no transaction, for the {@code REQUIRED}, {@code NESTED} and {@code MANDATORY}
     * propagations. As the transaction of an outer route is suspended there, a {@code REQUIRED} or
     * {@code NESTED} route starts a new transaction, like with Spring, and a {@code MANDATORY} one
     * fails.</p>
     *
     * @param withoutTransaction Whether the exchange is in a scope without a transaction
     * @return The transaction definition
     */
    private TransactionDefinition transactionDefinition(boolean withoutTransaction) {
        TransactionDefinition definition = transactionPolicy.getTransactionDefinition();
        if (!withoutTransaction) {
            return definition;
        }
        return switch (definition.getPropagationBehavior()) {
            case REQUIRED, NESTED -> {
                DefaultTransactionDefinition requiresNew = new DefaultTransactionDefinition(definition);
                requiresNew.setPropagationBehavior(TransactionDefinition.Propagation.REQUIRES_NEW);
                yield requiresNew;
            }
            case MANDATORY -> throw new IllegalTransactionStateException(
                "No existing transaction found for transaction marked with propagation 'mandatory'");
            default -> definition;
        };
    }

    /**
     * Whether the current Micronaut transaction is the scope of a {@code NOT_SUPPORTED} or
     * {@code NEVER} transaction, for example of a Micronaut method that sends the exchange.
     *
     * @return Whether the current Micronaut transaction scope has no transaction
     */
    private boolean isMicronautScopeWithoutTransaction() {
        return transactionPolicy.getTransactionOperations().findTransactionStatus()
            .map(status -> !status.isNewTransaction() && switch (status.getTransactionDefinition().getPropagationBehavior()) {
                case NOT_SUPPORTED, NEVER -> true;
                default -> false;
            })
            .orElse(false);
    }

    private boolean hasTransaction(TransactionDefinition.Propagation propagation, boolean withoutTransaction,
                                   TransactionScopes scopes, Object manager) {
        return switch (propagation) {
            case REQUIRED, REQUIRES_NEW, NESTED, MANDATORY -> true;
            case NOT_SUPPORTED, NEVER -> false;
            case SUPPORTS -> !withoutTransaction
                && (scopes.hasTransaction(manager) || transactionPolicy.getTransactionOperations().findTransactionStatus().isPresent());
        };
    }

    private void processInTransactionTemplate(Exchange exchange, TransactionDefinition definition, Throwable[] rollbackCause) {
        transactionPolicy.execute(definition, status -> {

            processByErrorHandler(exchange);
            if (forcedShutdown) {
                LOG.debug("Forced shutdown in progress, marking exchange for rollback: {}", exchange.getExchangeId());
                exchange.setRollbackOnly(true);
            }
            Exception exception = exchange.getException();
            if (exception != null || exchange.isRollbackOnly() || exchange.isRollbackOnlyLast()) {
                if (!status.isRollbackOnly()) {
                    status.setRollbackOnly();
                }
                LOG.trace("Throwing exception to roll back the transaction of {}", transactionPolicy);
                // throwing makes the transaction manager roll back
                Exception cause = exception != null ? exception : new TransactionRollbackException();
                rollbackCause[0] = cause;
                throw cause;
            }
            return null;
        });
    }

    private void processByErrorHandler(Exchange exchange) {
        awaitManager.process(new AsyncProcessorSupport() {
            @Override
            public boolean process(Exchange exchange, AsyncCallback callback) {
                return MicronautTransactionErrorHandler.super.process(exchange, callback);
            }
        }, exchange);
    }

    private void logTransactionCommit(String redelivered, String ids) {
        if ("true".equals(redelivered) && (rollbackLoggingLevel == LoggingLevel.INFO
            || rollbackLoggingLevel == LoggingLevel.WARN || rollbackLoggingLevel == LoggingLevel.ERROR)) {
            // tell that a redelivered message was committed this time
            LOG.info("Transaction commit ({}) redelivered({}) for {}", transactionKey, redelivered, ids);
        } else {
            LOG.debug("Transaction commit ({}) redelivered({}) for {}", transactionKey, redelivered, ids);
        }
    }

    private void logTransactionRollback(String redelivered, String ids, @Nullable Throwable e, boolean rollbackOnly) {
        Level level = switch (rollbackLoggingLevel) {
            case ERROR -> Level.ERROR;
            case WARN -> Level.WARN;
            case INFO -> Level.INFO;
            case DEBUG -> Level.DEBUG;
            case TRACE -> Level.TRACE;
            case OFF -> null;
        };
        if (level == null || !LOG.isEnabledForLevel(level)) {
            return;
        }
        if (rollbackOnly) {
            LOG.atLevel(level).log("Transaction rollback ({}) redelivered({}) for {} due exchange was marked for rollbackOnly",
                transactionKey, redelivered, ids);
        } else {
            LOG.atLevel(level).log("Transaction rollback ({}) redelivered({}) for {} caught: {}",
                transactionKey, redelivered, ids, e != null ? e.getMessage() : null);
        }
    }

    /**
     * The transaction scopes of an exchange, innermost last: the policies whose error handlers
     * process the exchange in a transaction, or without one for {@code NOT_SUPPORTED} and
     * {@code NEVER}. A copy of the exchange gets a copy of its scopes.
     */
    private static final class TransactionScopes implements SafeCopyProperty {

        private static final String PROPERTY = "CamelMicronautTransactionScopes";

        private final Deque<Scope> scopes;

        private TransactionScopes(Deque<Scope> scopes) {
            this.scopes = scopes;
        }

        static TransactionScopes of(Exchange exchange) {
            TransactionScopes scopes = exchange.getExchangeExtension().getSafeCopyProperty(PROPERTY, TransactionScopes.class);
            if (scopes == null) {
                scopes = new TransactionScopes(new ArrayDeque<>());
                exchange.getExchangeExtension().setSafeCopyProperty(PROPERTY, scopes);
            }
            return scopes;
        }

        /**
         * @param exchange The exchange
         * @return The key of the policy of the innermost scope, if any
         */
        static @Nullable String current(Exchange exchange) {
            TransactionScopes scopes = exchange.getExchangeExtension().getSafeCopyProperty(PROPERTY, TransactionScopes.class);
            Scope scope = scopes != null ? scopes.scopes.peekLast() : null;
            return scope != null ? scope.key() : null;
        }

        /**
         * @param manager The transaction manager
         * @return Whether the innermost scope of the transaction manager has a transaction
         */
        boolean hasTransaction(Object manager) {
            Scope scope = innermost(manager);
            return scope != null && scope.transactional();
        }

        /**
         * Whether the innermost scope of the transaction manager has no transaction. A scope without a
         * transaction only suspends the transaction of its own transaction manager: the transactions of the
         * other managers go on in it.
         *
         * @param manager The transaction manager
         * @return Whether the innermost scope of the transaction manager has no transaction
         */
        boolean isWithoutTransaction(Object manager) {
            Scope scope = innermost(manager);
            return scope != null && !scope.transactional();
        }

        private @Nullable Scope innermost(Object manager) {
            Iterator<Scope> iterator = scopes.descendingIterator();
            while (iterator.hasNext()) {
                Scope scope = iterator.next();
                if (scope.manager() == manager) {
                    return scope;
                }
            }
            return null;
        }

        void push(String key, Object manager, boolean transactional) {
            scopes.addLast(new Scope(key, manager, transactional));
        }

        void pop() {
            scopes.pollLast();
        }

        @Override
        public SafeCopyProperty safeCopy() {
            return new TransactionScopes(new ArrayDeque<>(scopes));
        }

        /**
         * @param key           The key of the policy
         * @param manager       The transaction manager of the policy
         * @param transactional Whether the scope has a transaction
         */
        private record Scope(String key, Object manager, boolean transactional) {
        }
    }

    /**
     * Rolls the transaction back when the exchange is marked for rollback without an exception.
     */
    private static final class TransactionRollbackException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        TransactionRollbackException() {
            super("Exchange marked for rollback", null, false, false);
        }
    }
}
