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
package io.micronaut.camel.micrometer;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.camel.CamelContext;
import org.apache.camel.Route;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.impl.event.RouteReloadedEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ClearOnReloadNotifierTest {

    @Test
    void onlyTheRouteMetricsOfTheReloadedContextAreRemoved() throws Exception {
        MeterRegistry registry = new SimpleMeterRegistry();
        registry.timer("camel.route.policy", "camelContext", "orders", "routeId", "checkout");
        registry.counter("camel.exchanges.total", "camelContext", "orders", "routeId", "checkout");
        registry.timer("camel.route.policy", "camelContext", "billing", "routeId", "checkout");
        registry.counter("camel.custom", "routeId", "checkout");
        registry.counter("http.server.requests", "camelContext", "orders", "routeId", "checkout");

        try (CamelContext context = new DefaultCamelContext()) {
            context.getCamelContextExtension().setName("orders");
            context.addRoutes(new RouteBuilder() {
                @Override
                public void configure() {
                    from("direct:checkout").routeId("checkout").log("${body}");
                }
            });
            context.start();
            Route route = context.getRoute("checkout");

            MicronautCamelMetricsService.ClearOnReloadNotifier notifier =
                new MicronautCamelMetricsService.ClearOnReloadNotifier(registry, "orders");
            // a reload of several routes clears the metrics once, after the last route
            notifier.notify(new RouteReloadedEvent(route, 1, 2));
            assertNotNull(registry.find("camel.route.policy").tag("camelContext", "orders").timer());

            notifier.notify(new RouteReloadedEvent(route, 2, 2));
            assertNull(registry.find("camel.route.policy").tag("camelContext", "orders").timer());
        }
        // the exchange counters, the meters of other contexts and the meters of the application stay
        assertNotNull(registry.find("camel.exchanges.total").counter());
        assertNotNull(registry.find("camel.route.policy").tag("camelContext", "billing").timer());
        assertNotNull(registry.find("camel.custom").counter());
        assertNotNull(registry.find("http.server.requests").counter());
    }
}
