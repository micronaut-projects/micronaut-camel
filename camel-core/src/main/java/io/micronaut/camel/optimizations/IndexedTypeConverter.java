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

import io.micronaut.core.annotation.Internal;
import org.apache.camel.CamelContext;
import org.apache.camel.impl.converter.DefaultTypeConverter;
import org.apache.camel.spi.Injector;
import org.apache.camel.spi.PackageScanClassResolver;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Camel's type converter, which finds the type converter loaders and the fallback type converters in a
 * {@link CamelServiceIndex}. The lists of the index are those of every jar of the application when it was built,
 * the jars without directory entries included, so the type converter does not read the list files of the classpath
 * when the index has them, unless the lists of the classpath are merged with those of the index, for jars added to
 * the classpath after the build. The merged lists have the order of the classpath, by which Camel chooses between
 * converters, followed by the class names that only the index has. The class names are added once.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class IndexedTypeConverter extends DefaultTypeConverter {

    private final Supplier<@Nullable CamelServiceIndex> index;
    private final boolean scanClasspath;

    IndexedTypeConverter(Supplier<@Nullable CamelServiceIndex> index, boolean scanClasspath, CamelContext camelContext,
                         PackageScanClassResolver resolver, Injector injector, boolean loadTypeConverters, boolean statisticsEnabled) {
        super(camelContext, resolver, injector, loadTypeConverters, statisticsEnabled);
        this.index = index;
        this.scanClasspath = scanClasspath;
    }

    @Override
    protected void findTypeConverterLoaderClasses(Collection<String> loaders, String basePath) throws IOException {
        List<String> indexed = indexed(basePath);
        if (indexed == null || scanClasspath) {
            super.findTypeConverterLoaderClasses(loaders, basePath);
        }
        if (indexed != null) {
            Set<String> present = new HashSet<>(loaders);
            for (String loader : indexed) {
                if (present.add(loader)) {
                    loaders.add(loader);
                }
            }
        }
    }

    @Override
    protected Collection<String> findFallbackTypeConverterClasses() throws IOException {
        List<String> indexed = indexed(META_INF_SERVICES_FALLBACK_TYPE_CONVERTER);
        if (indexed == null) {
            return super.findFallbackTypeConverterClasses();
        }
        // the classpath first: its order decides which of the fallback converters Camel tries first
        Set<String> converters = new LinkedHashSet<>(scanClasspath ? super.findFallbackTypeConverterClasses() : List.of());
        converters.addAll(indexed);
        return converters;
    }

    /**
     * @return Whether the list files of the classpath are merged with the lists of the index
     */
    boolean isScanClasspath() {
        return scanClasspath;
    }

    /**
     * @return The classes of a list file, none if the index does not have the file, or {@code null} without an index
     */
    private @Nullable List<String> indexed(String path) {
        CamelServiceIndex serviceIndex = index.get();
        return serviceIndex != null ? serviceIndex.list(path).orElse(List.of()) : null;
    }
}
