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
package io.micronaut.camel.optimizations;

import org.apache.camel.TypeConverterLoaderException;
import org.apache.camel.component.seda.SedaComponent;
import org.apache.camel.impl.engine.DefaultClassResolver;
import org.apache.camel.spi.PackageScanClassResolver;
import org.apache.camel.spi.TypeConverterLoader;
import org.apache.camel.spi.TypeConverterRegistry;
import org.apache.camel.support.PluginHelper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndexedCamelContextTest {

    @Test
    void findsExtensionsAndTypeConverterLoadersInTheIndex() throws Exception {
        CamelServiceIndex index = new CamelServiceIndex(
            Map.of("component/indexed-seda", SedaComponent.class.getName()),
            Map.of("TypeConverterLoader", List.of("org.apache.camel.converter.CamelBaseBulkConverterLoader", RecordingLoader.class.getName()))
        );
        try (IndexedCamelContext camelContext = new IndexedCamelContext(index)) {
            camelContext.start();

            // only the index names this component
            assertInstanceOf(SedaComponent.class, camelContext.getComponent("indexed-seda"));
            // the other components are still found on the classpath
            assertInstanceOf(SedaComponent.class, camelContext.getComponent("seda"));
            assertTrue(RecordingLoader.REGISTRIES.contains(camelContext.getTypeConverterRegistry()));
            assertEquals(42, camelContext.getTypeConverter().convertTo(Integer.class, "42"));
        }
    }

    @Test
    void cachesTheIndexedClassesInTheClassMap() {
        CamelServiceIndex index = new CamelServiceIndex(Map.of("component/indexed-seda", SedaComponent.class.getName()), Map.of());
        CountingClassResolver resolver = new CountingClassResolver();
        IndexedFactoryFinderResolver.IndexedFactoryFinder finder =
            new IndexedFactoryFinderResolver.IndexedFactoryFinder(() -> index, resolver, CamelServiceIndex.ROOT);

        for (int i = 0; i < 5; i++) {
            assertEquals(SedaComponent.class, finder.findClass("component/indexed-seda").orElseThrow());
            assertEquals(SedaComponent.class, finder.findOptionalClass("component/indexed-seda").orElseThrow());
        }

        assertEquals(1, resolver.resolved.get(), "the index is looked up once, then the class map of the finder");
    }

    @Test
    void readsOnlyTheIndexedTypeConverterListsUnlessAskedToMergeTheClasspath() throws Exception {
        String loaders = CamelServiceIndex.ROOT + "TypeConverterLoader";
        CamelServiceIndex index = new CamelServiceIndex(Map.of(), Map.of("TypeConverterLoader", List.of("com.example.First", "com.example.Second")));
        try (IndexedCamelContext camelContext = new IndexedCamelContext(index)) {
            IndexedTypeConverter indexOnly = new IndexedTypeConverter(() -> index, false, camelContext, PluginHelper.getPackageScanClassResolver(camelContext), null, false, false);
            IndexedTypeConverter merged = new IndexedTypeConverter(() -> index, true, camelContext, PluginHelper.getPackageScanClassResolver(camelContext), null, false, false);

            List<String> found = new ArrayList<>(List.of("com.example.Second"));
            indexOnly.findTypeConverterLoaderClasses(found, loaders);
            assertEquals(List.of("com.example.Second", "com.example.First"), found, "each class once, no classpath scan");

            List<String> all = new ArrayList<>();
            merged.findTypeConverterLoaderClasses(all, loaders);
            assertTrue(all.contains("org.apache.camel.converter.CamelBaseBulkConverterLoader"), all.toString());
            assertTrue(all.containsAll(List.of("com.example.First", "com.example.Second")), all.toString());
            assertEquals(all.size(), new HashSet<>(all).size(), "no duplicates");
        }
    }

    @Test
    void mergesTheTypeConverterListsOfTheClasspathWithTheIndexWhenAsked(@TempDir Path dir) throws Exception {
        // a list file the index missed, such as one of a jar added to the classpath after the build
        Path list = dir.resolve(CamelServiceIndex.ROOT + "TypeConverterLoader");
        Files.createDirectories(list.getParent());
        Files.writeString(list, ClasspathLoader.class.getName() + "\n");
        CamelServiceIndex index = new CamelServiceIndex(Map.of(), Map.of("TypeConverterLoader", List.of(RecordingLoader.class.getName())));
        Thread thread = Thread.currentThread();
        ClassLoader classLoader = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.toUri().toURL()}, IndexedCamelContextTest.class.getClassLoader())) {
            thread.setContextClassLoader(loader);
            // by default, only the lists of the index are read
            try (IndexedCamelContext camelContext = new IndexedCamelContext(index)) {
                camelContext.start();

                assertTrue(RecordingLoader.REGISTRIES.contains(camelContext.getTypeConverterRegistry()));
                assertFalse(ClasspathLoader.REGISTRIES.contains(camelContext.getTypeConverterRegistry()));
            }
            // micronaut.camel.service-index.scan-classpath=true merges the lists of the classpath
            try (IndexedCamelContext camelContext = new IndexedCamelContext(index, true)) {
                camelContext.start();

                assertTrue(RecordingLoader.REGISTRIES.contains(camelContext.getTypeConverterRegistry()));
                assertTrue(ClasspathLoader.REGISTRIES.contains(camelContext.getTypeConverterRegistry()));
            }
        } finally {
            thread.setContextClassLoader(classLoader);
        }
    }

    @Test
    void aListThatIsNotIndexedIsEmptyUnlessAskedToMergeTheClasspath(@TempDir Path added) throws Exception {
        // as a jar added to the classpath after the index was built
        Path list = added.resolve(CamelServiceIndex.ROOT + "FallbackTypeConverter");
        Files.createDirectories(list.getParent());
        Files.writeString(list, "com.example.Added\n");
        String loaders = CamelServiceIndex.ROOT + "TypeConverterLoader";
        CamelServiceIndex index = new CamelServiceIndex(Map.of(), Map.of());
        try (IndexedCamelContext camelContext = new IndexedCamelContext(index);
             URLClassLoader classLoader = new URLClassLoader(new URL[] {added.toUri().toURL()}, getClass().getClassLoader())) {
            PackageScanClassResolver resolver = PluginHelper.getPackageScanClassResolver(camelContext);
            resolver.addClassLoader(classLoader);
            IndexedTypeConverter indexOnly = new IndexedTypeConverter(() -> index, false, camelContext, resolver, null, false, false);
            IndexedTypeConverter merged = new IndexedTypeConverter(() -> index, true, camelContext, resolver, null, false, false);
            IndexedTypeConverter noIndex = new IndexedTypeConverter(() -> null, false, camelContext, resolver, null, false, false);

            List<String> found = new ArrayList<>();
            indexOnly.findTypeConverterLoaderClasses(found, loaders);
            assertEquals(List.of(), found, "no classpath scan");
            assertEquals(Set.of(), Set.copyOf(indexOnly.findFallbackTypeConverterClasses()), "no classpath scan");

            assertTrue(merged.findFallbackTypeConverterClasses().contains("com.example.Added"));
            assertTrue(noIndex.findFallbackTypeConverterClasses().contains("com.example.Added"));
            noIndex.findTypeConverterLoaderClasses(found, loaders);
            assertTrue(found.contains("org.apache.camel.converter.CamelBaseBulkConverterLoader"), found.toString());
        }
    }

    @Test
    void mergesTheFallbackConvertersInTheOrderOfTheClasspath(@TempDir Path dir) throws Exception {
        // as a jar put before the indexed one on the classpath after the index was built
        List<URL> classpath = new ArrayList<>();
        for (String name : List.of("Added", "Indexed")) {
            Path list = dir.resolve(name).resolve(CamelServiceIndex.ROOT + "FallbackTypeConverter");
            Files.createDirectories(list.getParent());
            Files.writeString(list, "com.example." + name + "\n");
            classpath.add(dir.resolve(name).toUri().toURL());
        }
        CamelServiceIndex index = new CamelServiceIndex(Map.of(), Map.of("FallbackTypeConverter", List.of("com.example.Indexed", "com.example.IndexOnly")));
        try (IndexedCamelContext camelContext = new IndexedCamelContext(index);
             URLClassLoader classLoader = new URLClassLoader(classpath.toArray(URL[]::new), getClass().getClassLoader())) {
            PackageScanClassResolver resolver = PluginHelper.getPackageScanClassResolver(camelContext);
            resolver.addClassLoader(classLoader);
            IndexedTypeConverter merged = new IndexedTypeConverter(() -> index, true, camelContext, resolver, null, false, false);
            IndexedTypeConverter camel = new IndexedTypeConverter(() -> null, false, camelContext, resolver, null, false, false);

            List<String> expected = new ArrayList<>(camel.findFallbackTypeConverterClasses());
            assertTrue(expected.containsAll(List.of("com.example.Added", "com.example.Indexed")), expected.toString());
            assertTrue(expected.indexOf("com.example.Added") < expected.indexOf("com.example.Indexed"), expected.toString());
            expected.add("com.example.IndexOnly");
            assertEquals(expected, new ArrayList<>(merged.findFallbackTypeConverterClasses()));
        }
    }

    public static class ClasspathLoader implements TypeConverterLoader {
        // the registries of the contexts that ran the loader
        static final Set<TypeConverterRegistry> REGISTRIES = ConcurrentHashMap.newKeySet();

        @Override
        public void load(TypeConverterRegistry registry) throws TypeConverterLoaderException {
            REGISTRIES.add(registry);
        }
    }

    /**
     * Counts the classes it resolves.
     */
    static final class CountingClassResolver extends DefaultClassResolver {
        final AtomicInteger resolved = new AtomicInteger();

        @Override
        public Class<?> resolveClass(String name) {
            resolved.incrementAndGet();
            return super.resolveClass(name);
        }
    }

    public static class RecordingLoader implements TypeConverterLoader {
        // the registries of the contexts that ran the loader
        static final Set<TypeConverterRegistry> REGISTRIES = ConcurrentHashMap.newKeySet();

        @Override
        public void load(TypeConverterRegistry registry) throws TypeConverterLoaderException {
            REGISTRIES.add(registry);
        }
    }
}
