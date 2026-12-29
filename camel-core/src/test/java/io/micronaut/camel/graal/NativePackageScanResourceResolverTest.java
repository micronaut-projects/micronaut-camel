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
package io.micronaut.camel.graal;

import org.apache.camel.CamelContext;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.spi.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the resolver with a JAR file system, which, like the resource file system of a native image, is
 * one per URI and is not found once it is closed.
 */
class NativePackageScanResourceResolverTest {

    private static final Set<String> ROUTES = Set.of("classpath:native-routes/first.yaml", "classpath:native-routes/second.yaml");

    @TempDir
    Path directory;

    private URI resources;
    private CamelContext camelContext;

    @BeforeEach
    void createResources() throws IOException {
        Path jar = directory.resolve("resources.jar");
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String name : List.of("native-routes/first.yaml", "native-routes/second.yaml", "native-routes/other.xml",
                "camel/indexed.route", "custom/bundled.route")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("- route: {}".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        resources = URI.create("jar:" + jar.toUri());
        camelContext = new DefaultCamelContext();
    }

    @AfterEach
    void close() throws Exception {
        camelContext.close();
    }

    @Test
    void findsTheResourcesOfAPattern() throws Exception {
        assertEquals(ROUTES, locations(resolver().findResources("classpath:native-routes/*.yaml")));
    }

    @Test
    void findsTheResourcesOfAPatternWithALeadingSlash() throws Exception {
        assertEquals(ROUTES, locations(resolver().findResources("classpath:/native-routes/*.yaml")));
    }

    @Test
    void keepsTheResourcesThatCamelFinds() throws Exception {
        // on the JVM, Camel finds the resources of the class path itself, so the resources of the image are not searched
        NativePackageScanResourceResolver resolver = new NativePackageScanResourceResolver();
        resolver.setCamelContext(camelContext);

        Set<String> found = locations(resolver.findResources("classpath:yaml-routes/*.yaml"));
        assertEquals(1, found.size(), found.toString());
        assertTrue(found.iterator().next().endsWith("yaml-routes/greeting.yaml"), found.toString());
    }

    @Test
    void closesTheFileSystemItOpened() throws Exception {
        resolver().findResources("classpath:native-routes/*.yaml");

        assertThrows(FileSystemNotFoundException.class, () -> FileSystems.getFileSystem(resources));
    }

    @Test
    void usesTheFileSystemThatIsOpen() throws Exception {
        try (FileSystem open = FileSystems.newFileSystem(resources, Map.of())) {
            assertEquals(ROUTES, locations(resolver().findResources("classpath:native-routes/*.yaml")));
            assertTrue(open.isOpen(), "the resolver leaves open the file system it did not open");
        }
    }

    @Test
    void searchesAtTheSameTimeFromSeveralContexts() throws Exception {
        List<NativePackageScanResourceResolver> resolvers = List.of(resolver(), resolver(), resolver());
        int searches = 24;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            List<Future<Set<String>>> results = new ArrayList<>();
            for (int i = 0; i < searches; i++) {
                NativePackageScanResourceResolver resolver = resolvers.get(i % resolvers.size());
                Callable<Set<String>> search = () -> {
                    start.await();
                    return locations(resolver.findResources("classpath:/native-routes/*.yaml"));
                };
                results.add(executor.submit(search));
            }
            start.countDown();
            for (Future<Set<String>> result : results) {
                assertEquals(ROUTES, result.get());
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void mergesTheIndexWithTheResourcesOfTheOtherDirectories() throws Exception {
        // the index lists the route directories only, such as camel/: a pattern of every directory also lists the others
        NativePackageScanResourceResolver resolver = new NativePackageScanResourceResolver(resources, List.of("camel/indexed.route"));
        resolver.setCamelContext(camelContext);

        assertEquals(Set.of("classpath:camel/indexed.route", "classpath:custom/bundled.route"),
            locations(resolver.findResources("classpath:**/*.route")));
    }

    @Test
    void usesTheIndexAloneForTheDirectoriesItLists() throws Exception {
        // an image that cannot list its resources, such as with runtime class loading, finds them in the index
        NativePackageScanResourceResolver resolver = new NativePackageScanResourceResolver(URI.create("jar:" + directory.resolve("missing.jar").toUri()),
            List.of("camel/indexed.route"));
        resolver.setCamelContext(camelContext);

        assertEquals(Set.of("classpath:camel/indexed.route"), locations(resolver.findResources("classpath:camel/*.route")));
    }

    private NativePackageScanResourceResolver resolver() {
        NativePackageScanResourceResolver resolver = new NativePackageScanResourceResolver(resources);
        resolver.setCamelContext(camelContext);
        return resolver;
    }

    private static Set<String> locations(Collection<Resource> resources) {
        return resources.stream().map(Resource::getLocation).collect(Collectors.toSet());
    }
}
