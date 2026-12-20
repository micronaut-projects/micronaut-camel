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
import io.micronaut.context.annotation.Requires;
import io.micronaut.messaging.MessagingApplication;
import io.micronaut.runtime.ApplicationConfiguration;
import io.micronaut.runtime.EmbeddedApplication;
import io.micronaut.runtime.Micronaut;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.ServiceStatus;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CamelApplicationTest {

    @Test
    void anApplicationThatProvidesItsOwnEmbeddedApplicationStarts() {
        // Micronaut.run() starts the single EmbeddedApplication bean of the context
        try (ApplicationContext context = Micronaut.build(new String[0])
            .properties(Map.<String, Object>of("spec.name", "CamelApplicationTest"))
            .banner(false)
            .start()) {

            EmbeddedApplication<?> application = context.getBean(EmbeddedApplication.class);

            assertInstanceOf(BatchApplication.class, application);
            assertTrue(application.isRunning());
            assertFalse(context.getBean(CamelApplication.class).isRunning());
            assertEquals(ServiceStatus.Started, context.getBean(CamelContext.class).getStatus());
        }
    }

    @Test
    void camelApplicationIsTheEmbeddedApplicationAlongsideMicronautMessaging() {
        // MessagingApplication is only a bean without another embedded application: CamelApplication
        // must not be conditional on the absence of one, or each condition evaluates the other
        // (not started: Micronaut.run() would wait for the application to be shut down)
        try (ApplicationContext context = ApplicationContext.run()) {

            assertInstanceOf(CamelApplication.class, context.getBean(EmbeddedApplication.class));
            assertFalse(context.containsBean(MessagingApplication.class));
        }
    }

    /**
     * An application's own embedded application that is not an HTTP server.
     */
    @Singleton
    @Requires(property = "spec.name", value = "CamelApplicationTest")
    static class BatchApplication implements EmbeddedApplication<BatchApplication> {

        private final ApplicationContext applicationContext;
        private final ApplicationConfiguration applicationConfiguration;
        private volatile boolean running;

        BatchApplication(ApplicationContext applicationContext, ApplicationConfiguration applicationConfiguration) {
            this.applicationContext = applicationContext;
            this.applicationConfiguration = applicationConfiguration;
        }

        @Override
        public ApplicationContext getApplicationContext() {
            return applicationContext;
        }

        @Override
        public ApplicationConfiguration getApplicationConfiguration() {
            return applicationConfiguration;
        }

        @Override
        public boolean isRunning() {
            return running;
        }

        @Override
        public boolean isShutdownHookNeeded() {
            return false;
        }

        @Override
        public BatchApplication start() {
            running = true;
            return this;
        }

        @Override
        public BatchApplication stop() {
            running = false;
            return this;
        }
    }

}
