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
package io.micronaut.camel.test;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.main.BaseMainSupport;
import org.apache.camel.main.MainListenerSupport;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the applications of several tests one after the other on one thread, as JUnit does, to check
 * that the Camel test annotations of one test do not change the Camel context of the next.
 */
class TestIsolationTest {

    @Test
    void excludedRoutesAreOnlyExcludedFromTheContextOfTheTest() throws Exception {
        ApplicationContext excluding = run(ExcludingTest.class, "orders");
        assertNull(excluding.getBean(CamelContext.class).getRoute("audit"));
        // stopping Camel clears its static options of the thread that stops it: here another thread, as when a
        // shutdown hook stops the application
        CompletableFuture.runAsync(excluding::close).get(30, TimeUnit.SECONDS);
        assertNull(DefaultCamelContext.getExcludeRoutes());

        try (ApplicationContext context = run(PlainTest.class, "orders")) {
            CamelContext camelContext = context.getBean(CamelContext.class);
            assertNotNull(camelContext.getRoute("orders"));
            assertNotNull(camelContext.getRoute("audit"), "the routes the previous test excluded are added");
        }
    }

    @Test
    void excludedRoutesAreAddedToTheConfiguredExcludePattern() {
        Map<String, Object> properties = Map.of("camel.main.java-routes-exclude-pattern", "**/TestRoutes$OrderRoutes");
        try (ApplicationContext context = run(ExcludingTest.class, "orders", properties)) {
            CamelContext camelContext = context.getBean(CamelContext.class);
            assertNull(camelContext.getRoute("orders"));
            assertNull(camelContext.getRoute("audit"));
        }
    }

    @Test
    void aFailedStartupOfAnAdvisedTestDoesNotStopTheNextContextFromStarting() {
        assertThrows(RuntimeException.class, () -> run(AdvisedTest.class, "failing").close());
        assertFalse(DefaultCamelContext.isNoStart());

        try (ApplicationContext context = run(PlainTest.class, "orders")) {
            assertTrue(context.getBean(CamelContext.class).isStarted());
        }
    }

    @Test
    void aStartupThatFailsAfterTheContextIsLeftStoppedDoesNotStopTheNextContextFromStarting() {
        FailingStart.SAW_NO_START.set(false);
        assertThrows(RuntimeException.class, () -> run(AdvisedTest.class, "failing-start").close());
        assertTrue(FailingStart.SAW_NO_START.get(), "the start failed while the context was to be left stopped");
        assertFalse(DefaultCamelContext.isNoStart());

        try (ApplicationContext context = run(PlainTest.class, "orders")) {
            assertTrue(context.getBean(CamelContext.class).isStarted());
        }
    }

    @Test
    void anAdvisedTestStartsTheContextItself() {
        try (ApplicationContext context = run(AdvisedTest.class, "orders")) {
            CamelContext camelContext = context.getBean(CamelContext.class);
            assertFalse(camelContext.isStarted());
            assertFalse(DefaultCamelContext.isNoStart());

            camelContext.start();

            assertTrue(camelContext.isStarted());
        }
    }

    @Test
    void theConfiguredShutdownTimeoutIsKept() {
        try (ApplicationContext context = run(PlainTest.class, "orders", Map.of("camel.main.shutdown-timeout", 3))) {
            assertShutdownTimeout(context, 3, TimeUnit.SECONDS);
        }
        try (ApplicationContext context = run(PlainTest.class, "orders", Map.of("camel.main.shutdownTimeout", 4))) {
            assertShutdownTimeout(context, 4, TimeUnit.SECONDS);
        }
    }

    @Test
    void theShutdownTimeoutOfTheTestWinsOverTheConfiguredOne() {
        try (ApplicationContext context = run(TimedTest.class, "orders", Map.of("camel.main.shutdown-timeout", 3))) {
            assertShutdownTimeout(context, 500, TimeUnit.MILLISECONDS);
        }
    }

    @Test
    void theShutdownTimeoutOfATestIsTenSecondsByDefault() {
        try (ApplicationContext context = run(PlainTest.class, "orders")) {
            assertShutdownTimeout(context, 10, TimeUnit.SECONDS);
        }
    }

    @Test
    void theEndpointsOfATestWithoutABeanDefinitionAreMocked() throws Exception {
        try (ApplicationContext context = run(MockingTest.class, "orders")) {
            assertEquals("shipped book", orderReceivedByTheMock(context));
        }
    }

    @Test
    void theEndpointsOfATestWithoutABeanDefinitionAreSkipped() throws Exception {
        try (ApplicationContext context = run(SkippingTest.class, "orders")) {
            assertEquals("book", orderReceivedByTheMock(context));
        }
    }

    @Test
    void theRoutesThatATestWithoutABeanDefinitionExcludesFromStartupAreNotStarted() {
        try (ApplicationContext context = run(NotStartingTest.class, "orders")) {
            CamelContext camelContext = context.getBean(CamelContext.class);
            assertTrue(camelContext.getRouteController().getRouteStatus("orders").isStarted());
            assertFalse(camelContext.getRouteController().getRouteStatus("audit").isStarted());
        }
    }

    private static String orderReceivedByTheMock(ApplicationContext context) throws Exception {
        CamelContext camelContext = context.getBean(CamelContext.class);
        MockEndpoint warehouse = camelContext.getEndpoint("mock:direct:warehouse", MockEndpoint.class);
        warehouse.expectedBodiesReceived("book");
        try (ProducerTemplate producer = camelContext.createProducerTemplate()) {
            String reply = producer.requestBody("direct:order", "book", String.class);
            warehouse.assertIsSatisfied();
            return reply;
        }
    }

    private static void assertShutdownTimeout(ApplicationContext context, long timeout, TimeUnit unit) {
        CamelContext camelContext = context.getBean(CamelContext.class);
        assertEquals(timeout, camelContext.getShutdownStrategy().getTimeout());
        assertEquals(unit, camelContext.getShutdownStrategy().getTimeUnit());
    }

    private static ApplicationContext run(Class<?> testClass, String routes) {
        return run(testClass, routes, Map.of());
    }

    private static ApplicationContext run(Class<?> testClass, String routes, Map<String, Object> properties) {
        Map<String, Object> all = new HashMap<>(properties);
        // what Micronaut Test sets for the running test
        all.put(CamelTestAnnotations.ACTIVE_TEST_CLASS, testClass.getName());
        all.put("camel.test.routes", routes);
        return ApplicationContext.run(all);
    }

    @ExcludeRoutes(TestRoutes.AuditRoutes.class)
    static final class ExcludingTest {
    }

    @UseAdviceWith
    static final class AdvisedTest {
    }

    @ShutdownTimeout(value = 500, timeUnit = TimeUnit.MILLISECONDS)
    static final class TimedTest {
    }

    @MockEndpoints
    static final class MockingTest {
    }

    @MockEndpointsAndSkip("direct:warehouse")
    static final class SkippingTest {
    }

    @AutoStartupExclude("audit")
    static final class NotStartingTest {
    }

    static final class PlainTest {
    }

    @Singleton
    @Requires(property = "camel.test.routes", value = "failing")
    static class FailingRoutes extends RouteBuilder {
        @Override
        public void configure() {
            throw new IllegalStateException("The routes cannot be configured");
        }
    }

    /**
     * Fails the start of Camel while the listener of {@link UseAdviceWith} has Camel's no-start option
     * set. The option is checked before and after the context starts, so that the start fails whichever
     * order camel-main calls the listeners in: after the listener of the test annotations sets the
     * option, or before it restores the option.
     */
    @Singleton
    @Requires(property = "camel.test.routes", value = "failing-start")
    static class FailingStart extends MainListenerSupport {
        static final AtomicBoolean SAW_NO_START = new AtomicBoolean();

        @Override
        public void beforeStart(BaseMainSupport main) {
            failIfLeftStopped();
        }

        @Override
        public void afterStart(BaseMainSupport main) {
            failIfLeftStopped();
        }

        private static void failIfLeftStopped() {
            if (DefaultCamelContext.isNoStart()) {
                SAW_NO_START.set(true);
                throw new IllegalStateException("Camel failed to start");
            }
        }
    }
}
