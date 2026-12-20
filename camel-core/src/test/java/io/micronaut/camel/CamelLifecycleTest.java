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
package io.micronaut.camel;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ShutdownEvent;
import io.micronaut.context.event.StartupEvent;
import io.micronaut.runtime.event.annotation.EventListener;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.ServiceStatus;
import org.apache.camel.builder.LambdaRouteBuilder;
import org.apache.camel.main.BaseMainSupport;
import org.apache.camel.main.MainListenerSupport;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CamelLifecycleTest {

    @Test
    void startupListenersOfTheApplicationCanSendToTheRoutes() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "CamelLifecycleTest"))) {
            assertEquals("Hello Fred", context.getBean(StartupSender.class).reply);
        }
    }

    @Test
    void camelIsStoppedBeforeTheShutdownListenersOfTheApplicationRun() {
        ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "CamelLifecycleTest"));
        ShutdownRecorder recorder = context.getBean(ShutdownRecorder.class);

        context.close();

        assertEquals(ServiceStatus.Stopped, recorder.statusOnShutdown);
    }

    @Test
    void camelIsShutDownOnce() {
        ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "CamelLifecycleTest"));
        StopRecorder recorder = context.getBean(StopRecorder.class);
        MicronautCamelMain main = context.getBean(MicronautCamelMain.class);

        context.close();
        main.shutdownCamel();

        assertEquals(List.of("beforeStop", "afterStop"), recorder.events);
    }

    @Factory
    @Requires(property = "spec.name", value = "CamelLifecycleTest")
    static class Routes {

        @Singleton
        LambdaRouteBuilder greetingRoute() {
            return rb -> rb.from("direct:greet").setBody(rb.simple("Hello ${body}"));
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelLifecycleTest")
    static class StartupSender {

        private final ProducerTemplate producerTemplate;
        volatile String reply;

        StartupSender(ProducerTemplate producerTemplate) {
            this.producerTemplate = producerTemplate;
        }

        @EventListener
        void onStartup(StartupEvent event) {
            reply = producerTemplate.requestBody("direct:greet", "Fred", String.class);
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelLifecycleTest")
    static class ShutdownRecorder {

        private final CamelContext camelContext;
        volatile ServiceStatus statusOnShutdown;

        ShutdownRecorder(CamelContext camelContext) {
            this.camelContext = camelContext;
        }

        @EventListener
        void onShutdown(ShutdownEvent event) {
            statusOnShutdown = camelContext.getStatus();
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelLifecycleTest")
    static class StopRecorder extends MainListenerSupport {

        final List<String> events = new ArrayList<>();

        @Override
        public void beforeStop(BaseMainSupport main) {
            events.add("beforeStop");
        }

        @Override
        public void afterStop(BaseMainSupport main) {
            events.add("afterStop");
        }
    }
}
