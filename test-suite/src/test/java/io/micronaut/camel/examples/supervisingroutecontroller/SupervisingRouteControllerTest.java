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
package io.micronaut.camel.examples.supervisingroutecontroller;

import io.micronaut.core.io.socket.SocketUtils;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.ServiceStatus;
import org.apache.camel.builder.NotifyBuilder;
import org.apache.camel.spi.SupervisingRouteController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ports the {@code supervising-route-controller} example of camel-spring-boot-examples, which has no test.
 * <p>
 * The routes are a Micronaut singleton, and the {@code camel.routecontroller.*} options come from
 * {@code application-example-supervising-route-controller.yml}, with a shorter initial delay. The actuator
 * and logging settings were dropped. The undertow consumers are served by camel-undertow on their own
 * ports, not by Micronaut: the test assigns them free ports rather than the fixed ports of the example. The
 * test checks that the supervising route controller starts the routes in the background, leaving the route
 * that is not auto-started stopped.
 */
@MicronautTest(environments = "example-supervising-route-controller")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SupervisingRouteControllerTest implements TestPropertyProvider {

    @Inject
    CamelContext camelContext;

    @Override
    public Map<String, String> getProperties() {
        // ports of the test rather than the fixed ports of the example, so that concurrent runs cannot clash
        return Map.of(
            "undertow.port", String.valueOf(SocketUtils.findAvailableTcpPort()),
            "undertow2.port", String.valueOf(SocketUtils.findAvailableTcpPort()),
            "undertow3.port", String.valueOf(SocketUtils.findAvailableTcpPort()));
    }

    @Test
    void routesAreStartedBySupervisingRouteController() throws InterruptedException {
        assertInstanceOf(SupervisingRouteController.class, camelContext.getRouteController());

        NotifyBuilder notify = new NotifyBuilder(camelContext)
            .fromRoute("foo").whenDone(1)
            .and().fromRoute("bar").whenDone(1)
            .create();

        assertTrue(notify.matches(10, TimeUnit.SECONDS));
        // the undertow routes are started in the background too, and a port that cannot be bound would leave one stopped
        awaitStarted("undertow");
        awaitStarted("undertow3");
        assertEquals(ServiceStatus.Stopped, camelContext.getRouteController().getRouteStatus("undertow2"));
    }

    private void awaitStarted(String routeId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (camelContext.getRouteController().getRouteStatus(routeId) != ServiceStatus.Started && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertEquals(ServiceStatus.Started, camelContext.getRouteController().getRouteStatus(routeId), routeId);
    }
}
