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
import io.micronaut.transaction.TransactionCallback;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionOperations;
import io.micronaut.transaction.TransactionStatus;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.LoggingLevel;
import org.apache.camel.Navigate;
import org.apache.camel.Processor;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.RollbackExchangeException;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.sql.SqlComponent;
import org.apache.camel.processor.errorhandler.RedeliveryErrorHandler;
import org.apache.camel.spi.TransactedPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest(transactional = false)
@Property(name = "spec.name", value = "TransactedRouteTest")
@Property(name = "datasources.default.url", value = "jdbc:h2:mem:transactedRoutes;DB_CLOSE_DELAY=-1;INIT=CREATE TABLE IF NOT EXISTS horses(name VARCHAR(255))")
@Property(name = "datasources.default.username", value = "sa")
@Property(name = "datasources.default.password", value = "")
@Property(name = "datasources.default.driver-class-name", value = "org.h2.Driver")
class TransactedRouteTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    DataSource dataSource;

    @Inject
    TransactionOperations<Connection> transactionOperations;

    @BeforeEach
    void deleteHorses() throws SQLException {
        execute("delete from horses");
    }

    @Test
    void transactedUsesTheRequiredPolicyByDefault() {
        TransactedPolicy policy = camelContext.getRegistry().findSingleByType(TransactedPolicy.class);
        assertInstanceOf(MicronautTransactionPolicy.class, policy);
        assertSame(policy, camelContext.getRegistry().lookupByNameAndType("PROPAGATION_REQUIRED", TransactedPolicy.class));
    }

    @Test
    void camelGetsADataSourceThatWorksOutsideTransactions() {
        DataSource camelDataSource = camelContext.getComponent("sql", SqlComponent.class).getDataSource();
        assertInstanceOf(DelegatingDataSource.class, camelDataSource);
        assertSame(DelegatingDataSource.unwrapDataSource(dataSource), DelegatingDataSource.unwrapDataSource(camelDataSource));

        producerTemplate.sendBody("direct:insert", "Varenne");

        assertEquals(List.of("Varenne"), horses());
        assertEquals(1, producerTemplate.requestBody("direct:count", null, Integer.class));
    }

    @Test
    void successfulRouteCommits() {
        producerTemplate.sendBody("direct:transacted", "Varenne");

        assertEquals(List.of("Varenne"), horses());
    }

    @Test
    void failingRouteRollsBack() {
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBodyAndHeader("direct:transacted", "Seabiscuit", "fail", true));

        assertInstanceOf(IllegalStateException.class, e.getCause());
        assertEquals(List.of(), horses());
    }

    @Test
    void rollbackRollsBack() {
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody("direct:rollback", "Seabiscuit"));

        assertInstanceOf(RollbackExchangeException.class, e.getCause());
        assertEquals(List.of(), horses());
    }

    @Test
    void markRollbackOnlyRollsBackWithoutAnError() {
        producerTemplate.sendBody("direct:mark-rollback-only", "Seabiscuit");

        assertEquals(List.of(), horses());
    }

    @Test
    void handledExceptionCommits() {
        assertEquals("handled", producerTemplate.requestBody("direct:handled", "Varenne", String.class));

        assertEquals(List.of("Varenne"), horses());
    }

    @Test
    void requiresNewCommitsIndependently() {
        assertThrows(CamelExecutionException.class, () -> producerTemplate.sendBody("direct:outer", "Outer"));

        assertEquals(List.of("Inner"), horses());
    }

    @Test
    void routeJoinsTheCallersTransaction() {
        transactionOperations.executeWrite(status -> {
            producerTemplate.sendBody("direct:transacted", "Varenne");
            assertEquals(List.of("Varenne"), producerTemplate.requestBody("direct:names", null, List.class));
            status.setRollbackOnly();
            return null;
        });

        assertEquals(List.of(), horses());
    }

    @Test
    void mandatoryRequiresATransaction() {
        assertThrows(CamelExecutionException.class, () -> producerTemplate.sendBody("direct:mandatory", "Varenne"));
        assertEquals(List.of(), horses());

        transactionOperations.executeWrite(status -> producerTemplate.requestBody("direct:mandatory", "Varenne"));
        assertEquals(List.of("Varenne"), horses());
    }

    @Test
    void jdbcComponentJoinsTheTransaction() {
        producerTemplate.sendBodyAndHeader("direct:jdbc", "insert into horses(name) values (:?name)", "name", "Varenne");
        assertThrows(CamelExecutionException.class, () -> producerTemplate.sendBodyAndHeaders("direct:jdbc",
            "insert into horses(name) values (:?name)", Map.of("name", "Seabiscuit", "fail", true)));

        assertEquals(List.of("Varenne"), horses());
    }

    @Test
    void configuredErrorHandlerRedeliversInTheTransaction() {
        RedeliveringRoutes.ATTEMPTS.set(0);
        RedeliveringRoutes.TRANSACTIONS.clear();

        producerTemplate.sendBody("direct:redelivered", "Varenne");

        assertEquals(3, RedeliveringRoutes.ATTEMPTS.get());
        // each attempt runs in the transaction of the first one
        assertEquals(3, RedeliveringRoutes.TRANSACTIONS.size());
        assertInstanceOf(Connection.class, RedeliveringRoutes.TRANSACTIONS.get(0));
        RedeliveringRoutes.TRANSACTIONS.forEach(transaction -> assertSame(RedeliveringRoutes.TRANSACTIONS.get(0), transaction));
        assertEquals(List.of("Varenne"), horses());
    }

    @Test
    void nestedRollsBackOnlyItsSavepoint() {
        producerTemplate.sendBody("direct:nested-outer", "Outer");

        assertEquals(List.of("Outer"), horses());
    }

    @Test
    void requiredAfterNotSupportedStartsATransaction() {
        producerTemplate.sendBody("direct:not-supported-outer", "Outer");

        assertEquals(List.of("Outer"), horses());
    }

    @Test
    void mandatoryAfterNotSupportedFails() {
        assertThrows(CamelExecutionException.class, () -> producerTemplate.sendBody("direct:not-supported-mandatory", "Outer"));

        assertEquals(List.of(), horses());
    }

    @Test
    void nestedRequiresNewKeepsTheOuterTransaction() {
        assertThrows(CamelExecutionException.class, () -> producerTemplate.sendBody("direct:requires-new-outer", "Outer"));

        assertEquals(List.of("Inner"), horses());
    }

    @Test
    void failedRollbackOfOnlyTheLastTransactionFailsTheExchange() {
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody("direct:failing-rollback", "Seabiscuit"));

        assertInstanceOf(IllegalStateException.class, e.getCause());
        assertEquals("Rollback failed", e.getCause().getMessage());
        assertEquals(List.of(), horses());
    }

    @Test
    void errorOfTheTransactionManagerFailsTheExchange() {
        CamelExecutionException e = assertTimeoutPreemptively(Duration.ofSeconds(10),
            () -> assertThrows(CamelExecutionException.class, () -> producerTemplate.sendBody("direct:erroring", "Varenne")));

        assertInstanceOf(AssertionError.class, e.getCause());
        assertEquals(List.of(), horses());
    }

    @Test
    void unknownExecutorServiceOfTheErrorHandlerFails() {
        Exception e = assertThrows(Exception.class, () -> camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                errorHandler(new MicronautTransactionErrorHandlerDefinition().executorServiceRef("missingExecutor"));

                from("direct:missing-executor")
                    .routeId("missing-executor")
                    .transacted()
                    .to("direct:insert");
            }
        }));

        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        assertInstanceOf(IllegalArgumentException.class, cause);
        assertTrue(cause.getMessage().contains("missingExecutor"), cause.getMessage());
    }

    @Test
    void camelCannotCloseTheConnectionOfTheTransaction() {
        DataSource camelDataSource = camelContext.getComponent("sql", SqlComponent.class).getDataSource();

        transactionOperations.executeWrite(status -> {
            try {
                Connection connection = camelDataSource.getConnection();
                assertSame(connection, connection.unwrap(Connection.class));
                assertTrue(connection.isWrapperFor(Connection.class));

                connection.close();

                assertTrue(connection.isClosed());
                assertThrows(SQLException.class, connection::createStatement);
                assertTrue(!status.getConnection().isClosed());
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
    }

    @Test
    void gracefulShutdownCommitsInflightTransactions() throws Exception {
        ShutdownRoutes.reset();
        CompletableFuture<Object> sent = producerTemplate.asyncRequestBody("direct:shutdown", "Varenne");
        assertTrue(ShutdownRoutes.entered.await(10, TimeUnit.SECONDS));
        List<RedeliveryErrorHandler> errorHandlers = transactionErrorHandlers(ShutdownRoutes.ROUTE_ID);
        assertTrue(!errorHandlers.isEmpty());
        try {
            CompletableFuture<Void> stopped = CompletableFuture.runAsync(() -> stopRoute(ShutdownRoutes.ROUTE_ID, 30));
            // the shutdown strategy prepares the error handlers, then waits for the in-flight exchange
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (errorHandlers.stream().noneMatch(TransactedRouteTest::isPreparingShutdown) && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(errorHandlers.stream().anyMatch(TransactedRouteTest::isPreparingShutdown));
            ShutdownRoutes.release.countDown();

            sent.get(10, TimeUnit.SECONDS);
            stopped.get(10, TimeUnit.SECONDS);
            assertEquals(List.of("Varenne"), horses());
        } finally {
            ShutdownRoutes.release.countDown();
            camelContext.getRouteController().startRoute(ShutdownRoutes.ROUTE_ID);
        }
    }

    @Test
    void forcedShutdownRollsBackInflightTransactions() throws Exception {
        ShutdownRoutes.reset();
        CompletableFuture<Object> sent = producerTemplate.asyncRequestBody("direct:shutdown", "Seabiscuit");
        assertTrue(ShutdownRoutes.entered.await(10, TimeUnit.SECONDS));
        try {
            // the exchange outlives the timeout of the shutdown, which is then forced
            stopRoute(ShutdownRoutes.ROUTE_ID, 1);
            ShutdownRoutes.release.countDown();

            try {
                sent.get(10, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                // the stopped route may also reject the rest of the exchange
            }
            assertEquals(List.of(), horses());
        } finally {
            ShutdownRoutes.release.countDown();
            camelContext.getRouteController().startRoute(ShutdownRoutes.ROUTE_ID);
        }
    }

    private void stopRoute(String routeId, long timeoutSeconds) {
        try {
            camelContext.getRouteController().stopRoute(routeId, timeoutSeconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private List<RedeliveryErrorHandler> transactionErrorHandlers(String routeId) {
        List<RedeliveryErrorHandler> errorHandlers = new ArrayList<>();
        collectTransactionErrorHandlers(camelContext.getRoute(routeId).navigate(), errorHandlers);
        return errorHandlers;
    }

    @SuppressWarnings("unchecked")
    private static void collectTransactionErrorHandlers(Navigate<Processor> navigate, List<RedeliveryErrorHandler> errorHandlers) {
        if (navigate == null || !navigate.hasNext()) {
            return;
        }
        for (Processor processor : navigate.next()) {
            if (processor instanceof MicronautTransactionErrorHandler errorHandler) {
                errorHandlers.add(errorHandler);
            }
            if (processor instanceof Navigate<?> child) {
                collectTransactionErrorHandlers((Navigate<Processor>) child, errorHandlers);
            }
        }
    }

    private static boolean isPreparingShutdown(RedeliveryErrorHandler errorHandler) {
        try {
            Field field = RedeliveryErrorHandler.class.getDeclaredField("preparingShutdown");
            field.setAccessible(true);
            return field.getBoolean(errorHandler);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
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

    private void execute(String sql) throws SQLException {
        try (Connection connection = DelegatingDataSource.unwrapDataSource(dataSource).getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "TransactedRouteTest")
    static class RedeliveringRoutes extends RouteBuilder {

        static final AtomicInteger ATTEMPTS = new AtomicInteger();
        static final List<Object> TRANSACTIONS = new CopyOnWriteArrayList<>();

        private final TransactionOperations<Connection> transactionOperations;

        RedeliveringRoutes(TransactionOperations<Connection> transactionOperations) {
            this.transactionOperations = transactionOperations;
        }

        @Override
        public void configure() {
            errorHandler(new MicronautTransactionErrorHandlerDefinition()
                .rollbackLoggingLevel(LoggingLevel.INFO)
                .maximumRedeliveries(2)
                .redeliveryDelay(0));

            from("direct:redelivered")
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})")
                .process(exchange -> {
                    TRANSACTIONS.add(transactionOperations.findTransactionStatus()
                        .<Object>map(TransactionStatus::getConnection)
                        .orElse("no transaction"));
                    if (ATTEMPTS.incrementAndGet() < 3) {
                        throw new IllegalStateException("Attempt " + ATTEMPTS.get());
                    }
                });
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "TransactedRouteTest")
    static class ShutdownRoutes extends RouteBuilder {

        static final String ROUTE_ID = "transacted-shutdown";

        static volatile CountDownLatch entered = new CountDownLatch(1);
        static volatile CountDownLatch release = new CountDownLatch(1);

        static void reset() {
            entered = new CountDownLatch(1);
            release = new CountDownLatch(1);
        }

        @Override
        public void configure() {
            from("direct:shutdown")
                .routeId(ROUTE_ID)
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})")
                .process(exchange -> {
                    entered.countDown();
                    release.await(30, TimeUnit.SECONDS);
                });
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "TransactedRouteTest")
    static class Routes extends RouteBuilder {

        private final TransactionOperations<Connection> transactionOperations;

        Routes(TransactionOperations<Connection> transactionOperations) {
            this.transactionOperations = transactionOperations;
        }

        @Override
        public void configure() {
            from("direct:insert")
                .to("sql:insert into horses(name) values (:#${body})");

            from("direct:count")
                .to("sql:select count(*) from horses?outputType=SelectOne");

            from("direct:names")
                .to("sql:select name from horses?outputType=SelectList")
                .process(exchange -> {
                    List<?> rows = exchange.getMessage().getBody(List.class);
                    exchange.getMessage().setBody(rows.stream().map(row -> ((Map<?, ?>) row).get("NAME")).toList());
                });

            from("direct:transacted")
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})")
                .filter(header("fail"))
                    .throwException(new IllegalStateException("Forced failure"));

            from("direct:rollback")
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})")
                .rollback("Forced rollback");

            from("direct:mark-rollback-only")
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})")
                .markRollbackOnly();

            from("direct:handled")
                .onException(IllegalStateException.class)
                    .handled(true)
                    .setBody(constant("handled"))
                .end()
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})")
                .throwException(new IllegalStateException("Handled failure"));

            from("direct:outer")
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})")
                .setBody(constant("Inner"))
                .to("direct:inner")
                .throwException(new IllegalStateException("Outer failure"));

            from("direct:inner")
                .transacted("PROPAGATION_REQUIRES_NEW")
                .to("sql:insert into horses(name) values (:#${body})");

            from("direct:jdbc")
                .transacted()
                .to("jdbc:default?useHeadersAsParameters=true&resetAutoCommit=false")
                .filter(header("fail"))
                    .throwException(new IllegalStateException("Forced failure"));

            // a transaction manager whose rollback fails
            from("direct:failing-rollback")
                .policy(new MicronautTransactionPolicy<>(new FailingRollbackTransactionOperations(transactionOperations)))
                .to("sql:insert into horses(name) values (:#${body})")
                .markRollbackOnlyLast();

            // a transaction manager failing with an error
            from("direct:erroring")
                .policy(new MicronautTransactionPolicy<>(new ErroringTransactionOperations()))
                .to("sql:insert into horses(name) values (:#${body})");

            from("direct:mandatory")

                .transacted("PROPAGATION_MANDATORY")
                .to("sql:insert into horses(name) values (:#${body})");

            // a savepoint of the outer transaction, of the same policy, which only rolls back the inner insert
            from("direct:nested-outer")
                .transacted("PROPAGATION_NESTED")
                .to("sql:insert into horses(name) values (:#${body})")
                .setBody(constant("Inner"))
                .to("direct:nested-inner");

            from("direct:nested-inner")
                .transacted("PROPAGATION_NESTED")
                .to("sql:insert into horses(name) values (:#${body})")
                .markRollbackOnlyLast();

            // the REQUIRED route called without a transaction starts its own, which only rolls back the inner insert
            from("direct:not-supported-outer")
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})")
                .setBody(constant("Inner"))
                .to("direct:not-supported");

            from("direct:not-supported")
                .transacted("PROPAGATION_NOT_SUPPORTED")
                .to("direct:required-again");

            from("direct:required-again")
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})")
                .markRollbackOnlyLast();

            from("direct:not-supported-mandatory")
                .transacted()
                .to("sql:insert into horses(name) values (:#${body})")
                .to("direct:not-supported-then-mandatory");

            from("direct:not-supported-then-mandatory")
                .transacted("PROPAGATION_NOT_SUPPORTED")
                .to("direct:mandatory");

            // the outer transaction of the same policy goes on after the inner one, and rolls back the outer inserts
            from("direct:requires-new-outer")
                .transacted("PROPAGATION_REQUIRES_NEW")
                .to("sql:insert into horses(name) values (:#${body})")
                .setBody(constant("Inner"))
                .to("direct:requires-new-inner")
                .setBody(constant("After"))
                .to("sql:insert into horses(name) values (:#${body})")
                .throwException(new IllegalStateException("Outer failure"));

            from("direct:requires-new-inner")
                .transacted("PROPAGATION_REQUIRES_NEW")
                .to("sql:insert into horses(name) values (:#${body})");

        }
    }

    /**
     * Rolls back with a transaction manager, then fails as if the rollback had failed.
     */
    record FailingRollbackTransactionOperations(TransactionOperations<Connection> delegate) implements TransactionOperations<Connection> {

        @Override
        public Connection getConnection() {
            return delegate.getConnection();
        }

        @Override
        public boolean hasConnection() {
            return delegate.hasConnection();
        }

        @Override
        public Optional<TransactionStatus<Connection>> findTransactionStatus() {
            return delegate.findTransactionStatus();
        }

        @Override
        public boolean managesTransaction(TransactionStatus<Connection> status) {
            return delegate.managesTransaction(status);
        }

        @Override
        public <R> R execute(TransactionDefinition definition, TransactionCallback<Connection, R> callback) {
            try {
                return delegate.execute(definition, callback);
            } catch (RuntimeException e) {
                throw new IllegalStateException("Rollback failed", e);
            }
        }
    }

    /**
     * Fails with an error when it runs a transaction.
     */
    static final class ErroringTransactionOperations implements TransactionOperations<Connection> {

        @Override
        public Connection getConnection() {
            throw new AssertionError("No connection");
        }

        @Override
        public boolean hasConnection() {
            return false;
        }

        @Override
        public Optional<TransactionStatus<Connection>> findTransactionStatus() {
            return Optional.empty();
        }

        @Override
        public boolean managesTransaction(TransactionStatus<Connection> status) {
            return false;
        }

        @Override
        public <R> R execute(TransactionDefinition definition, TransactionCallback<Connection, R> callback) {
            throw new AssertionError("Forced transaction manager error");
        }
    }
}
