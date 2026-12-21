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
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The test instances whose tests run at the same time, as Spock features of a parallel specification do, keep the
 * services that Camel created for them until they finish.
 */
class ConcurrentInstancesTest {

    @Test
    void aStartingInstanceDoesNotReleaseTheServicesOfARunningOne() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "ConcurrentInstancesTest"))) {
            TestExecutionListener listener = context.getBeansOfType(TestExecutionListener.class).stream()
                .filter(CamelTestInstancePostProcessor.class::isInstance)
                .findFirst()
                .orElseThrow();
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

    private static TestContext testContext(ApplicationContext context, Object instance) {
        return new TestContext(context, Feature.class, null, instance, null, "feature", false);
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
}
