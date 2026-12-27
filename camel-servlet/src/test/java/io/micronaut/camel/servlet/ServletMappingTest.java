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
package io.micronaut.camel.servlet;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import jakarta.inject.Singleton;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code camel.servlet.mapping.*} options.
 */
class ServletMappingTest {

    @Test
    void theMappingIsConfigurable() {
        try (EmbeddedServer server = start(Map.of(
            "camel.servlet.mapping.context-path", "/services/*",
            "camel.servlet.mapping.servlet-name", "Services",
            "camel.component.servlet.servlet-name", "Services"));
             HttpClient client = HttpClient.create(server.getURL())) {
            BlockingHttpClient http = client.toBlocking();

            assertEquals("pong", http.retrieve("/services/ping"));
            HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> http.retrieve("/camel/ping"));
            assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
        }
    }

    @Test
    void theServletPathsAreBelowTheServerContextPath() {
        try (EmbeddedServer server = start(Map.of("micronaut.server.context-path", "/app"));
             HttpClient client = HttpClient.create(server.getURL())) {
            assertEquals("pong", client.toBlocking().retrieve("/app/camel/ping"));
        }
    }

    @Test
    void theServletIsNotRegisteredByDefault() {
        // the Micronaut server filters, such as those of Micronaut Security, do not see the requests of the servlet
        // without the routes of the other tests: their consumers would wait in the registry of the JVM for the servlet
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", "ServletMappingTest.default"))) {
            assertFalse(server.getApplicationContext().containsBean(CamelServletInitializer.class));
        }
    }

    @Test
    void theServletCanBeDisabled() {
        // without the routes of the other tests: their consumers would wait in the registry of the JVM for the servlet
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", "ServletMappingTest.default",
            "camel.servlet.mapping.enabled", "false"))) {
            assertFalse(server.getApplicationContext().containsBean(CamelServletInitializer.class));
        }
    }

    @Test
    void aMappingOfAnotherServletFailsTheStartup() {
        // the mapping of the Micronaut servlet; without the routes of the other tests, as the failed startup would leave
        // their consumers in the registry of the JVM
        RuntimeException e = assertThrows(RuntimeException.class, () -> ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", "ServletMappingTest.default",
            "camel.servlet.mapping.enabled", "true",
            "camel.servlet.mapping.context-path", "/*")).close());

        assertTrue(causes(e).stream().anyMatch(cause -> cause instanceof IllegalStateException
                && cause.getMessage().contains("camel.servlet.mapping.context-path")),
            () -> "the startup failure names the option: " + causes(e));
    }

    @Test
    void theMicronautRoutesThatTheMappingHidesAreReported() {
        Logger logger = (Logger) LoggerFactory.getLogger(CamelServletInitializer.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (EmbeddedServer server = start(Map.of("test.controllers", "true"));
             HttpClient client = HttpClient.create(server.getURL())) {
            BlockingHttpClient http = client.toBlocking();

            List<String> warnings = appender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
            assertEquals(1, warnings.size(), warnings::toString);
            assertTrue(warnings.get(0).contains("/camel/status"), warnings.get(0));
            // a path that only starts with the same letters, such as the /camelroutes management endpoint
            assertFalse(warnings.get(0).contains("/camelroutes"), warnings.get(0));

            // the Camel servlet serves /camel/*, and Micronaut the paths next to it
            assertEquals("pong", http.retrieve("/camel/ping"));
            assertEquals("routes", http.retrieve("/camelroutes"));
            HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> http.retrieve("/camel/status"));
            assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void anExtensionMappingHidesNoRouteFromTheMicronautPathMapping() {
        Logger logger = (Logger) LoggerFactory.getLogger(CamelServletInitializer.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        // the container selects the path mapping of the Micronaut servlet, /*, before the extension mapping
        try (EmbeddedServer server = start(Map.of("test.controllers", "true", "camel.servlet.mapping.context-path", "*.do"));
             HttpClient client = HttpClient.create(server.getURL())) {
            List<String> warnings = appender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();

            assertEquals(List.of(), warnings);
            assertEquals("status", client.toBlocking().retrieve("/status.do"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void theMappingsAreRankedAsTheContainersRankThem() {
        assertTrue(MicronautRoutes.isHidden("/camel/status", "/camel/*", "/*"));
        assertTrue(MicronautRoutes.isHidden("/camel", "/camel/*", "/*"));
        assertFalse(MicronautRoutes.isHidden("/camelroutes", "/camel/*", "/*"));
        assertFalse(MicronautRoutes.isHidden("/status.do", "*.do", "/*"));
        assertTrue(MicronautRoutes.isHidden("/status.do", "*.do", "/app/*"));
        assertTrue(MicronautRoutes.isHidden("/app/api/status", "/app/api/*", "/app/*"));
        assertFalse(MicronautRoutes.isHidden("/app/status", "/app/api/*", "/app/*"));
        assertTrue(MicronautRoutes.isHidden("/health", "/health", "/*"));
        assertFalse(MicronautRoutes.isHidden("/health", "/", "/*"));
    }

    private static List<Throwable> causes(Throwable e) {
        List<Throwable> causes = new ArrayList<>();
        for (Throwable cause = e; cause != null && !causes.contains(cause); cause = cause.getCause()) {
            causes.add(cause);
        }
        return causes;
    }

    private static EmbeddedServer start(Map<String, Object> properties) {
        Map<String, Object> all = new HashMap<>(properties);
        all.put("spec.name", "ServletMappingTest");
        all.putIfAbsent("camel.servlet.mapping.enabled", "true");
        return ApplicationContext.run(EmbeddedServer.class, all);
    }

    @Singleton
    @Requires(property = "spec.name", value = "ServletMappingTest")
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            from("servlet:ping").setBody(constant("pong"));
        }
    }

    @Controller
    @Requires(property = "spec.name", value = "ServletMappingTest")
    @Requires(property = "test.controllers", value = "true")
    static class Controllers {

        /**
         * Below the mapping of the Camel servlet.
         */
        @Get("/camel/status")
        String status() {
            return "status";
        }

        /**
         * Next to the mapping of the Camel servlet.
         */
        @Get("/camelroutes")
        String routes() {
            return "routes";
        }

        /**
         * With the extension of an extension mapping of the Camel servlet.
         */
        @Get("/status.do")
        String statusDo() {
            return "status";
        }
    }
}
