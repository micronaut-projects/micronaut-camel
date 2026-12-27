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
package io.micronaut.camel.cli;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.ApplicationContext;
import org.apache.camel.CamelContext;
import org.apache.camel.spi.CliConnector;
import org.apache.camel.spi.CliConnectorFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Camel CLI connector. The test suite runs with its own {@code user.home}, where the connector
 * writes its files.
 */
class CliConnectorTest {

    private static final File LOCK_FILE = new File(System.getProperty("user.home"),
        ".camel/" + ProcessHandle.current().pid());

    @Test
    void theConnectorReportsAMicronautApplication() {
        try (ApplicationContext context = ApplicationContext.run()) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            assertInstanceOf(MicronautCliConnector.class, camelContext.hasService(CliConnector.class));
            CliConnectorFactory factory = context.getBean(CliConnectorFactory.class);
            assertEquals("Micronaut", factory.getRuntime());
            assertTrue(LOCK_FILE.isFile(), "the CLI finds the application with its lock file");
        }
        // the files are removed when the application stops
        assertFalse(LOCK_FILE.exists());
    }

    @Test
    void stoppingTheApplicationFromTheCliClosesTheApplicationContext() throws Exception {
        ApplicationContext context = ApplicationContext.run();
        try {
            assertTrue(LOCK_FILE.isFile());

            // camel stop <pid> deletes the lock file
            assertTrue(LOCK_FILE.delete());

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (context.isRunning()) {
                assertTrue(System.nanoTime() < deadline, "the application context was not closed");
                Thread.sleep(50);
            }
        } finally {
            if (context.isRunning()) {
                context.close();
            }
        }
    }

    @Test
    void theConnectorCanBeDisabled() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("camel.cli.enabled", "false"))) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            assertNull(camelContext.hasService(CliConnector.class));
            assertFalse(LOCK_FILE.exists());
        }
    }

    @Test
    void theApplicationContextIsClosedOnceHoweverOftenTheConnectorIsTerminated() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(MicronautCliConnector.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        ApplicationContext context = ApplicationContext.run();
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            CliConnector connector = context.getBean(CamelContext.class).hasService(CliConnector.class);
            CountDownLatch start = new CountDownLatch(1);
            for (int i = 0; i < 4; i++) {
                executor.execute(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    connector.sigterm();
                });
            }
            start.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (context.isRunning()) {
                assertTrue(System.nanoTime() < deadline, "the application context was not closed");
                Thread.sleep(50);
            }
            // a second terminate thread would log after it started
            Thread.sleep(500);
            assertEquals(1, appender.list.stream()
                .filter(event -> event.getFormattedMessage().contains("closing the application context"))
                .count());
        } finally {
            executor.shutdownNow();
            logger.detachAppender(appender);
            if (context.isRunning()) {
                context.close();
            }
        }
    }

    @Test
    void theMainClassIsReadFromAJarWhosePathHasSpaces(@TempDir Path directory) throws IOException {
        Path jar = Files.createDirectories(directory.resolve("my apps")).resolve("orders service.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "com.example.Application");
        try (OutputStream out = Files.newOutputStream(jar); JarOutputStream ignored = new JarOutputStream(out, manifest)) {
            // only the manifest
        }

        assertEquals("com.example.Application", MicronautCliConnectorFactory.mainClass(jar + " --port 8080"));
        assertEquals("com.example.Application", MicronautCliConnectorFactory.mainClass(jar.toString()));
        assertEquals("com.example.Application", MicronautCliConnectorFactory.mainClass("com.example.Application --port 8080"));
        assertNull(MicronautCliConnectorFactory.mainClass(directory.resolve("missing.jar") + " --port 8080"));
        assertNull(MicronautCliConnectorFactory.mainClass(null));
    }

    @Test
    void theFactoryIsTheConnectorFactoryOfCamel() {
        try (ApplicationContext context = ApplicationContext.run()) {
            assertSame(context.getBean(CliConnectorFactory.class),
                context.getBean(CamelContext.class).getCamelContextExtension().getContextPlugin(CliConnectorFactory.class));
        }
    }
}
