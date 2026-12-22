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

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.micrometer.messagehistory.MicrometerMessageHistoryNamingStrategy;
import org.apache.camel.component.micrometer.routepolicy.MicrometerRoutePolicyNamingStrategy;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.EventHelper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClearOnReloadNotifierTest {

    @Test
    void theRouteMetricsOfTheRoutesThatAreNotReloadedKeepRecording() throws Exception {
        MeterRegistry registry = new SimpleMeterRegistry();
        try (CamelContext context = context(registry, null)) {
            ProducerTemplate producer = context.createProducerTemplate();
            producer.sendBody("direct:checkout", "order");
            producer.sendBody("direct:billing", "invoice");
            Timer contextTimer = registry.find("camel.route.policy").tag("routeId", "").timer();
            assertNotNull(contextTimer);

            reload(context, "checkout");

            producer.sendBody("direct:billing", "invoice");
            producer.sendBody("direct:checkout", "order");
            assertEquals(2, routeTimer(registry, "billing").count(), "the timer of a route that is not reloaded is still exported");
            assertEquals(1, routeTimer(registry, "checkout").count(), "the route policy resets the timer of the reloaded route");
            assertEquals(4, registry.find("camel.route.policy").tag("routeId", "").timer().count(), "the context timer is still exported");
        }
    }

    @Test
    void theMessageHistoryOfTheReloadedRoutesIsClearedWithTheLegacyNames() throws Exception {
        MeterRegistry registry = new SimpleMeterRegistry();
        try (CamelContext context = context(registry, "legacy")) {
            ProducerTemplate producer = context.createProducerTemplate();
            producer.sendBody("direct:checkout", "order");
            producer.sendBody("direct:billing", "invoice");
            assertEquals("CamelMessageHistory", messageHistories(registry, "checkout").get(0).getId().getName());
            String exchangesTotal = MicrometerRoutePolicyNamingStrategy.LEGACY.getExchangesTotalName(context.getRoute("billing"));

            reload(context, "checkout");

            assertTrue(messageHistories(registry, "checkout").isEmpty(), "the message history of the reloaded route is removed");
            assertEquals(1, messageHistories(registry, "billing").size(), "the message history of the other routes stays");
            producer.sendBody("direct:billing", "invoice");
            Counter billingExchanges = registry.find(exchangesTotal).tag("routeId", "billing").counter();
            assertNotNull(billingExchanges, "the exchange counters stay");
            assertEquals(2, billingExchanges.count());
        }
    }

    @Test
    void onlyTheMetricsOfTheReloadedContextAreRemoved() throws Exception {
        MeterRegistry registry = new SimpleMeterRegistry();
        registry.timer("camel.message.history", "camelContext", "billing", "kind", "CamelMessageHistory", "routeId", "checkout");
        registry.timer("camel.message.history", "kind", "CamelMessageHistory", "routeId", "checkout");
        registry.counter("http.server.requests", "camelContext", "orders", "routeId", "checkout");
        try (CamelContext context = context(registry, null)) {
            context.createProducerTemplate().sendBody("direct:checkout", "order");

            reload(context, "checkout");
        }
        assertEquals(2, registry.find("camel.message.history").timers().size(), "the message history of other contexts stays");
        assertNotNull(registry.find("http.server.requests").counter(), "the meters of the application stay");
    }

    private static CamelContext context(MeterRegistry registry, String namingStrategy) throws Exception {
        return context(registry, namingStrategy, "checkout", "billing");
    }

    private static CamelContext context(MeterRegistry registry, String namingStrategy, String... routeIds) throws Exception {
        CamelContext context = new DefaultCamelContext();
        context.getCamelContextExtension().setName("orders");
        MicronautCamelMetricsService metrics = new MicronautCamelMetricsService(() -> registry);
        metrics.setCamelContext(context);
        metrics.setEnableMessageHistory(true);
        metrics.setNamingStrategy(namingStrategy);
        context.addService(metrics);
        for (String routeId : routeIds) {
            context.addRoutes(routes(routeId));
        }
        context.start();
        return context;
    }

    @Test
    void theMessageHistoryOfARouteIsClearedWhenAReloadRemovesTheOnlyRoute() throws Exception {
        MeterRegistry registry = new SimpleMeterRegistry();
        try (CamelContext context = context(registry, null, "checkout")) {
            context.createProducerTemplate().sendBody("direct:checkout", "order");
            assertEquals(1, messageHistories(registry, "checkout").size());

            // the reload removes the route, and no route is left whose reload Camel would notify
            context.getRouteController().stopRoute("checkout");
            context.removeRoute("checkout");

            assertTrue(messageHistories(registry, "checkout").isEmpty(), "the message history of the removed route is removed");
        }
    }

    private static RouteBuilder routes(String routeId) {
        return new RouteBuilder() {
            @Override
            public void configure() {
                from("direct:" + routeId).routeId(routeId).log("${body}");
            }
        };
    }

    /**
     * Reloads a route as Camel's route reload strategies do: the route is removed, added again, and its
     * reload is notified once it runs.
     */
    private static void reload(CamelContext context, String routeId) throws Exception {
        context.getRouteController().stopRoute(routeId);
        context.removeRoute(routeId);
        context.addRoutes(routes(routeId));
        EventHelper.notifyRouteReloaded(context, context.getRoute(routeId), 1, 1);
    }

    private static Timer routeTimer(MeterRegistry registry, String routeId) {
        Timer timer = registry.find("camel.route.policy").tag("routeId", routeId).timer();
        assertNotNull(timer, routeId);
        return timer;
    }

    private static List<Meter> messageHistories(MeterRegistry registry, String routeId) {
        return registry.getMeters().stream()
            .filter(meter -> MicrometerMessageHistoryNamingStrategy.MESSAGE_HISTORIES.test(meter.getId()))
            .filter(meter -> routeId.equals(meter.getId().getTag("routeId")))
            .toList();
    }
}
