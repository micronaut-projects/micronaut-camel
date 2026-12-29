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
package io.micronaut.camel.aot.suite;

import io.micronaut.camel.optimizations.IndexedCamelContext;
import io.micronaut.context.ApplicationContext;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.component.timer.TimerComponent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * An application optimized with the {@code camel.service.index} optimization of Micronaut AOT. It checks that Camel
 * finds its extensions and type converters in the index that the optimization generated, and exits with a non-zero
 * status otherwise.
 */
public final class Application {

    private static final Logger LOG = LoggerFactory.getLogger(Application.class);

    private Application() {
    }

    /**
     * Starts the application, checks the Camel context and stops.
     *
     * @param args The arguments of the application
     */
    public static void main(String[] args) {
        List<String> failures = new ArrayList<>();
        try (ApplicationContext applicationContext = ApplicationContext.run(args)) {
            CamelContext camelContext = applicationContext.getBean(CamelContext.class);
            if (!(camelContext instanceof IndexedCamelContext indexed)) {
                failures.add("the Camel context is a " + camelContext.getClass().getName() + ", not an IndexedCamelContext");
            } else {
                check(failures, indexed.getIndex().className("component/timer").isPresent(), "the index has the timer component");
                check(failures, indexed.getIndex().list("TypeConverterLoader").isPresent(), "the index has the type converter loaders");
            }
            // resolved by name from the index, not part of the routes
            check(failures, camelContext.getComponent("timer") instanceof TimerComponent, "the timer component is found");
            // a type converter of camel-base, loaded from the indexed list of loaders
            check(failures, "42".equals(camelContext.getTypeConverter().convertTo(String.class, 42)), "the type converters are loaded");
            try (ProducerTemplate producer = camelContext.createProducerTemplate()) {
                Object reply = producer.requestBody("direct:shout", "camel");
                check(failures, "CAMEL!".equals(reply), "the route replies, got " + reply);
            }
        } catch (Exception e) {
            LOG.error("The application failed", e);
            failures.add("the application failed: " + e);
        }
        if (failures.isEmpty()) {
            System.out.println("Camel uses the index of Micronaut AOT");
        } else {
            failures.forEach(failure -> System.err.println("FAILED: " + failure));
            System.exit(1);
        }
    }

    private static void check(List<String> failures, boolean condition, String description) {
        if (!condition) {
            failures.add(description);
        }
    }
}
