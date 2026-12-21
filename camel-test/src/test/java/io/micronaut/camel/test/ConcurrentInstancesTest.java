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

import io.micronaut.camel.inject.CamelPostProcess;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.context.TestContext;
import io.micronaut.test.context.TestExecutionListener;
import org.apache.camel.CamelContext;
import org.apache.camel.Consume;
import org.apache.camel.Produce;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.ServiceStatus;
import org.apache.camel.StatefulService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The test instances whose tests run at the same time, as Spock features of a parallel specification do, keep the
 * services that Camel created for them until they finish.
 */
class ConcurrentInstancesTest {

    @Test
    void aStartingInstanceDoesNotReleaseTheServicesOfARunningOne() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "ConcurrentInstancesTest"))) {
            TestExecutionListener listener = listener(context);
            Feature first = new Feature();
            Feature second = new Feature();

            listener.beforeTestExecution(testContext(context, first));
            listener.beforeTestExecution(testContext(context, second));

            // Camel calls the first of the instances that consume from an endpoint
            second.template.sendBody("direct:orders", "one");
            assertEquals(List.of("one"), first.received);
            assertEquals(List.of(), second.received);

            listener.afterTestExecution(testContext(context, first));
            second.template.sendBody("direct:orders", "three");
            assertEquals(List.of("one"), first.received, "the finished instance receives nothing");
            assertEquals(List.of("three"), second.received, "the second instance keeps its services and takes over");

            listener.afterTestExecution(testContext(context, second));
            assertEquals(ServiceStatus.Stopped, ((StatefulService) second.template).getStatus(), "released once both finished");
            assertTrue(context.getBean(CamelContext.class).hasServices(ProducerTemplate.class).stream()
                .noneMatch(service -> service == first.template || service == second.template));
        }
    }

    @Test
    void anInstanceKeepsItsServicesUntilItsLastRunningTestFinishes() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "ConcurrentInstancesTest"))) {
            TestExecutionListener listener = listener(context);
            Feature feature = new Feature();
            listener.beforeTestExecution(testContext(context, feature));
            ProducerTemplate template = feature.template;
            // a second test of the same instance does not process it again
            listener.beforeTestExecution(testContext(context, feature));
            assertSame(template, feature.template);

            listener.afterTestExecution(testContext(context, feature));
            feature.template.sendBody("direct:orders", "one");
            assertEquals(List.of("one"), feature.received, "the instance keeps its services while a test runs");

            listener.afterTestExecution(testContext(context, feature));
            assertEquals(ServiceStatus.Stopped, ((StatefulService) feature.template).getStatus(), "released after its last test");
        }
    }

    @Test
    void theInstancesOfAClassWhoseTestsDidNotFinishAreReleasedWithTheClass() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "ConcurrentInstancesTest"))) {
            TestExecutionListener listener = listener(context);
            Feature feature = new Feature();
            HeldFeature other = new HeldFeature();
            // processed first, so that the services of the feature are its own
            listener.beforeTestExecution(testContext(context, other));
            listener.beforeTestExecution(testContext(context, feature));

            // as when a test framework skips the callback after a test
            listener.afterTestClass(testContext(context, feature));

            assertEquals(ServiceStatus.Stopped, ((StatefulService) feature.template).getStatus(), "released with its class");
            assertEquals(ServiceStatus.Started, ((StatefulService) other.template).getStatus(), "an instance of another class stays");
            listener.afterTestExecution(testContext(context, other));
        }
    }

    @Test
    void anInstanceFinishesWhileAnotherDispatches() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "ConcurrentInstancesTest"))) {
            TestExecutionListener listener = listener(context);
            HeldFeature first = new HeldFeature();
            HeldFeature second = new HeldFeature();
            listener.beforeTestExecution(testContext(context, first));
            listener.beforeTestExecution(testContext(context, second));

            // the predicate of the first instance holds the dispatch until the first instance has finished, then matches
            Order order = new Order();
            CompletableFuture<Void> sent = CompletableFuture.runAsync(() -> second.template.sendBody("direct:held", order));
            assertTrue(order.evaluating.await(10, TimeUnit.SECONDS), "the dispatch reaches the predicate");
            listener.afterTestExecution(testContext(context, first));
            order.finished.countDown();

            sent.get(10, TimeUnit.SECONDS);
            assertEquals(List.of(), first.received);
            assertEquals(List.of(order), second.received, "the dispatch goes on to the running instance");
            listener.afterTestExecution(testContext(context, second));
        }
    }

    private static TestExecutionListener listener(ApplicationContext context) {
        return context.getBeansOfType(TestExecutionListener.class).stream()
            .filter(CamelTestInstancePostProcessor.class::isInstance)
            .findFirst()
            .orElseThrow();
    }

    private static TestContext testContext(ApplicationContext context, Object instance) {
        return new TestContext(context, instance.getClass(), null, instance, null, "feature", false);
    }

    @Prototype
    @CamelPostProcess
    @Requires(property = "spec.name", value = "ConcurrentInstancesTest")
    static class Feature {

        final List<String> received = new CopyOnWriteArrayList<>();

        @Produce("direct:unused")
        ProducerTemplate template;

        // the endpoint that both instances consume from
        @Consume("direct:orders")
        public void orders(String body) {
            received.add(body);
        }
    }

    /**
     * An order that every predicate accepts, whose first evaluation waits until the test lets it go on.
     */
    public static final class Order {

        final CountDownLatch evaluating = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
        private final AtomicBoolean held = new AtomicBoolean();

        /**
         * @return Whether a consumer accepts the order: always, so that only a finished instance can turn it down
         * @throws InterruptedException if the wait is interrupted
         */
        public boolean accept() throws InterruptedException {
            if (held.compareAndSet(false, true)) {
                evaluating.countDown();
                // a timeout fails the dispatch, and so the test, rather than turning the order down
                assertTrue(finished.await(10, TimeUnit.SECONDS), "the test lets the predicate go on");
            }
            return true;
        }
    }

    @Prototype
    @CamelPostProcess
    @Requires(property = "spec.name", value = "ConcurrentInstancesTest")
    static class HeldFeature {

        final List<Order> received = new CopyOnWriteArrayList<>();

        @Produce("direct:unused")
        ProducerTemplate template;

        @Consume(value = "direct:held", predicate = "${body.accept()}")
        public void orders(Order order) {
            received.add(order);
        }
    }
}
