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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionOperations;
import io.micronaut.transaction.exceptions.UnexpectedRollbackException;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.ErrorHandlerFactory;
import org.apache.camel.Exchange;
import org.apache.camel.LoggingLevel;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.RuntimeCamelException;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.RedeliveryPolicyDefinition;
import org.apache.camel.model.errorhandler.DefaultErrorHandlerDefinition;
import org.apache.camel.model.errorhandler.RefErrorHandlerDefinition;
import org.apache.camel.model.errorhandler.TransactionErrorHandlerDefinition;
import org.apache.camel.processor.errorhandler.RedeliveryPolicy;
import org.apache.camel.spi.CamelLogger;
import org.apache.camel.spi.ThreadPoolProfile;
import org.apache.camel.support.ExpressionAdapter;
import org.apache.camel.trait.message.MessageTrait;
import org.apache.camel.trait.message.RedeliveryTraitPayload;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The settings of the error handler of transacted routes, and the propagations of the policies.
 */
@MicronautTest(transactional = false)
@Property(name = "spec.name", value = "TransactionErrorHandlerConfigurationTest")
@Property(name = "datasources.default.url", value = "jdbc:h2:mem:errorHandlerConfiguration;DB_CLOSE_DELAY=-1;INIT=CREATE TABLE IF NOT EXISTS horses(name VARCHAR(255))")
@Property(name = "datasources.default.username", value = "sa")
@Property(name = "datasources.default.password", value = "")
@Property(name = "datasources.default.driver-class-name", value = "org.h2.Driver")
class TransactionErrorHandlerConfigurationTest {

    private static final String ROUTE = "configured";
    private static final String INSERT = "sql:insert into horses(name) values (:#${body})";

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    DataSource dataSource;

    @Inject
    TransactionOperations<Connection> transactionOperations;

    private final Logger logger = (Logger) LoggerFactory.getLogger(MicronautTransactionErrorHandler.class);
    private final ListAppender<ILoggingEvent> events = new ListAppender<>();

    @BeforeEach
    void setUp() throws SQLException {
        deleteHorses();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.TRACE);
    }

    @AfterEach
    void tearDown() throws Exception {
        logger.detachAppender(events);
        logger.setLevel(null);
        if (camelContext.getRoute(ROUTE) != null) {
            removeRoute();
        }
    }

    @Test
    void rollbacksAreLoggedAtTheConfiguredLevel() throws Exception {
        for (LoggingLevel level : List.of(LoggingLevel.ERROR, LoggingLevel.WARN, LoggingLevel.INFO, LoggingLevel.DEBUG, LoggingLevel.TRACE)) {
            events.list.clear();
            addFailingRoute(new MicronautTransactionErrorHandlerDefinition().rollbackLoggingLevel(level));

            assertFails();

            assertEquals(List.of(Level.toLevel(level.name())), rollbackLevels(), level.name());
            removeRoute();
        }
    }

    @Test
    void rollbacksAreNotLoggedWhenTheLevelIsOff() throws Exception {
        addFailingRoute(new MicronautTransactionErrorHandlerDefinition().rollbackLoggingLevel(LoggingLevel.OFF));

        assertFails();

        assertEquals(List.of(), rollbackLevels());
    }

    @Test
    void theCommitOfARedeliveredMessageIsLoggedLikeItsRollback() throws Exception {
        add(new MicronautTransactionErrorHandlerDefinition().rollbackLoggingLevel(LoggingLevel.INFO), route ->
            route.from("direct:configured").routeId(ROUTE).transacted().to(INSERT));

        producerTemplate.send("direct:configured", exchange -> {
            exchange.getMessage().setBody("Varenne");
            exchange.getMessage().setPayloadForTrait(MessageTrait.REDELIVERY, RedeliveryTraitPayload.IS_REDELIVERY);
        });

        assertTrue(events.list.stream().anyMatch(event -> event.getLevel() == Level.INFO
            && event.getFormattedMessage().startsWith("Transaction commit")));
        assertEquals(List.of("Varenne"), horses());
    }

    @Test
    void theRedeliveryPolicyCanBeABean() throws Exception {
        assertEquals(3, attempts(new MicronautTransactionErrorHandlerDefinition().redeliveryPolicyRef("twoRedeliveries")));
    }

    @Test
    void theRedeliveryPolicyCanBeADefinition() throws Exception {
        assertEquals(2, attempts(new MicronautTransactionErrorHandlerDefinition().redeliveryPolicyRef("oneRedelivery")));
    }

    @Test
    void aRedeliveryPolicyAndAReferenceToOneAreRefused() {
        Exception e = assertThrows(Exception.class, () -> addFailingRoute(new MicronautTransactionErrorHandlerDefinition()
            .redeliveryPolicyRef("twoRedeliveries").maximumRedeliveries(1)));

        assertTrue(rootCause(e).getMessage().contains("redeliveryPolicyRef"), rootCause(e).getMessage());
    }

    @Test
    void redeliveriesGoOnWhileThePredicateMatches() throws Exception {
        AtomicInteger retries = new AtomicInteger();

        assertEquals(4, attempts(new MicronautTransactionErrorHandlerDefinition()
            .retryWhile(new ExpressionAdapter() {
                @Override
                public Object evaluate(Exchange exchange) {
                    return retries.incrementAndGet() <= 3;
                }
            })
            .redeliveryDelay(0)));
    }

    @Test
    void theExecutorServiceCanBeABeanOrAThreadPoolProfile() throws Exception {
        camelContext.getExecutorServiceManager().registerThreadPoolProfile(new ThreadPoolProfile("redeliveryProfile"));
        for (String executor : List.of("redeliveryExecutor", "redeliveryProfile")) {
            assertEquals(2, attempts(new MicronautTransactionErrorHandlerDefinition()
                .executorServiceRef(executor).maximumRedeliveries(1).redeliveryDelay(0)), executor);
            removeRoute();
        }
        ScheduledExecutorService executorService = Executors.newSingleThreadScheduledExecutor();
        try {
            assertEquals(2, attempts(new MicronautTransactionErrorHandlerDefinition()
                .executorService(executorService).maximumRedeliveries(1).redeliveryDelay(0)));
        } finally {
            executorService.shutdownNow();
        }
    }

    @Test
    void failuresAreLoggedWithTheConfiguredLogger() throws Exception {
        Logger failures = (Logger) LoggerFactory.getLogger("transactions.failures");
        failures.addAppender(events);
        try {
            addFailingRoute(new MicronautTransactionErrorHandlerDefinition()
                .rollbackLoggingLevel(LoggingLevel.OFF).logger(new CamelLogger(failures)).loggingLevel(LoggingLevel.WARN));

            assertFails();

            assertTrue(events.list.stream().anyMatch(event -> event.getLoggerName().equals("transactions.failures")
                && event.getLevel() == Level.WARN));
        } finally {
            failures.detachAppender(events);
        }
    }

    @Test
    void anErrorHandlerReferenceIsResolved() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        add(new RefErrorHandlerDefinition("redeliveringErrorHandler"), route -> route.from("direct:configured").routeId(ROUTE)
            .transacted()
            .process(exchange -> fail(attempts)));

        assertFails();

        assertEquals(3, attempts.get());
    }

    @Test
    void theErrorHandlerRunsARouteWithoutTransactedInItsPolicy() throws Exception {
        add(new MicronautTransactionErrorHandlerDefinition().transactedPolicyRef("PROPAGATION_REQUIRES_NEW"), route ->
            route.from("direct:configured").routeId(ROUTE)
                .pipeline()
                    .to(INSERT)
                    .throwException(new IllegalStateException("Forced failure"))
                .end());

        transactionOperations.executeWrite(status -> {
            assertFails();
            assertFalse(status.isRollbackOnly());
            return null;
        });

        // rolled back in a transaction of its own, which the caller's commit does not bring back
        assertEquals(1, rollbackLevels().size());
        assertEquals(List.of(), horses());
    }

    @Test
    void theErrorHandlerUsesTheRequiredPolicyByDefault() throws Exception {
        add(new MicronautTransactionErrorHandlerDefinition(), route ->
            route.from("direct:configured").routeId(ROUTE).to(INSERT));

        transactionOperations.executeWrite(status -> {
            producerTemplate.sendBody("direct:configured", "Seabiscuit");
            status.setRollbackOnly();
            return null;
        });

        assertEquals(List.of(), horses());
    }

    @Test
    void anotherTransactionalErrorHandlerIsRefused() {
        Exception e = assertThrows(Exception.class, () -> add(new OtherTransactionErrorHandlerDefinition(), route ->
            route.from("direct:configured").routeId(ROUTE).transacted().to(INSERT)));

        Throwable cause = rootCause(e);
        assertInstanceOf(RuntimeCamelException.class, cause);
        assertTrue(cause.getMessage().contains(MicronautTransactionErrorHandlerDefinition.class.getName()), cause.getMessage());
    }

    @Test
    void aCopyOfTheErrorHandlerKeepsItsSettings() throws Exception {
        MicronautTransactionErrorHandlerDefinition definition = new MicronautTransactionErrorHandlerDefinition();
        definition.redeliveryPolicyRef("twoRedeliveries");

        assertEquals(3, attempts(definition.copyDefinition()));
    }

    @Test
    void aResumedRouteCommits() throws Exception {
        add(new MicronautTransactionErrorHandlerDefinition(), route ->
            route.from("direct:configured").routeId(ROUTE).transacted().to(INSERT));
        camelContext.getRouteController().suspendRoute(ROUTE);
        camelContext.getRouteController().resumeRoute(ROUTE);

        producerTemplate.sendBody("direct:configured", "Varenne");

        assertEquals(List.of("Varenne"), horses());
    }

    @Test
    void supportsJoinsATransactionAndRunsWithoutOne() throws Exception {
        addFailingRoute("PROPAGATION_SUPPORTS");

        assertFails();
        assertEquals(List.of("Seabiscuit"), horses());

        deleteHorses();
        // the route marks the transaction it joined for rollback
        assertThrows(UnexpectedRollbackException.class, () -> transactionOperations.executeWrite(status -> {
            assertFails();
            return null;
        }));
        assertEquals(List.of(), horses());
    }

    @Test
    void neverFailsInATransaction() throws Exception {
        addFailingRoute("PROPAGATION_NEVER");

        assertFails();
        assertEquals(List.of("Seabiscuit"), horses());

        deleteHorses();
        transactionOperations.executeWrite(status -> assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody("direct:configured", "Seabiscuit")));
        assertEquals(List.of(), horses());
    }

    @Test
    void requiredStartsATransactionInAMicronautScopeWithoutOne() throws Exception {
        addFailingRoute("PROPAGATION_REQUIRED");

        transactionOperations.execute(TransactionDefinition.of(TransactionDefinition.Propagation.NOT_SUPPORTED), status -> {
            assertFails();
            return null;
        });

        assertEquals(List.of(), horses());
    }

    @Test
    void aPolicyRunsCallbacks() {
        MicronautTransactionPolicy<Connection> policy = new MicronautTransactionPolicy<>(transactionOperations);

        assertSame(transactionOperations, policy.getTransactionOperations());
        assertEquals("MicronautTransactionPolicy[REQUIRED]", policy.toString());
        assertEquals(true, policy.execute(status -> transactionOperations.findTransactionStatus().isPresent()));
        // the callback has the connection type of the transaction operations
        assertEquals(false, policy.execute(status -> status.getConnection().getAutoCommit()));
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    /**
     * @return How many times a failing processor is called
     */
    private int attempts(DefaultErrorHandlerDefinition errorHandler) throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        add(errorHandler, route -> route.from("direct:configured").routeId(ROUTE).transacted().process(exchange -> fail(attempts)));
        assertFails();
        return attempts.get();
    }

    private static void fail(AtomicInteger attempts) {
        attempts.incrementAndGet();
        throw new IllegalStateException("Forced failure");
    }

    private void addFailingRoute(DefaultErrorHandlerDefinition errorHandler) throws Exception {
        add(errorHandler, route -> route.from("direct:configured").routeId(ROUTE)
            .transacted()
            .to(INSERT)
            .throwException(new IllegalStateException("Forced failure")));
    }

    private void addFailingRoute(String policy) throws Exception {
        add(new MicronautTransactionErrorHandlerDefinition(), route -> route.from("direct:configured").routeId(ROUTE)
            .transacted(policy)
            .to(INSERT)
            .throwException(new IllegalStateException("Forced failure")));
    }

    private void add(ErrorHandlerFactory errorHandler, RouteConfigurer configurer) throws Exception {
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                errorHandler(errorHandler);
                configurer.configure(this);
            }
        });
    }

    private void assertFails() {
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody("direct:configured", "Seabiscuit"));
        assertEquals("Forced failure", e.getCause().getMessage());
    }

    private List<Level> rollbackLevels() {
        return events.list.stream()
            .filter(event -> event.getFormattedMessage().startsWith("Transaction rollback"))
            .map(ILoggingEvent::getLevel)
            .toList();
    }

    private void removeRoute() throws Exception {
        camelContext.getRouteController().stopRoute(ROUTE);
        camelContext.removeRoute(ROUTE);
    }

    private void deleteHorses() throws SQLException {
        try (Connection connection = DelegatingDataSource.unwrapDataSource(dataSource).getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("delete from horses");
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

    @FunctionalInterface
    interface RouteConfigurer {

        void configure(RouteBuilder route);
    }

    /**
     * An error handler for other transactions than those of Micronaut.
     */
    static final class OtherTransactionErrorHandlerDefinition extends TransactionErrorHandlerDefinition {

        @Override
        public DefaultErrorHandlerDefinition copyDefinition() {
            return new OtherTransactionErrorHandlerDefinition();
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "TransactionErrorHandlerConfigurationTest")
    static class ErrorHandlerBeans {

        @Singleton
        @Named("twoRedeliveries")
        RedeliveryPolicy twoRedeliveries() {
            RedeliveryPolicy policy = new RedeliveryPolicy();
            policy.setMaximumRedeliveries(2);
            policy.setRedeliveryDelay(0);
            return policy;
        }

        @Singleton
        @Named("oneRedelivery")
        RedeliveryPolicyDefinition oneRedelivery() {
            return new RedeliveryPolicyDefinition().maximumRedeliveries(1).redeliveryDelay(0);
        }

        @Singleton
        @Named("redeliveryExecutor")
        ScheduledExecutorService redeliveryExecutor() {
            return Executors.newSingleThreadScheduledExecutor();
        }

        @Singleton
        @Named("redeliveringErrorHandler")
        MicronautTransactionErrorHandlerDefinition redeliveringErrorHandler() {
            MicronautTransactionErrorHandlerDefinition definition = new MicronautTransactionErrorHandlerDefinition();
            definition.maximumRedeliveries(2).redeliveryDelay(0);
            return definition;
        }
    }
}
