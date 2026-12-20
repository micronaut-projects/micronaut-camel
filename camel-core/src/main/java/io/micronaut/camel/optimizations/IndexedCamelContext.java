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
import org.apache.camel.TypeConverter;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.spi.FactoryFinderResolver;
import org.apache.camel.support.PluginHelper;
import org.jspecify.annotations.Nullable;

/**
 * A Camel context that finds its extensions and type converter loaders in a {@link CamelServiceIndex}.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class IndexedCamelContext extends DefaultCamelContext {

    /**
     * Whether the type converter merges the type converter lists of the classpath with those of the index, for the
     * jars added to the classpath after the index was built: {@code false} by default.
     */
    public static final String SCAN_CLASSPATH = "micronaut.camel.service-index.scan-classpath";

    private final CamelServiceIndex index;
    private final boolean scanClasspath;

    /**
     * Creates a context that is not initialized, whose type converter reads only the type converter lists of the index.
     *
     * @param index The index of Camel's service files
     */
    public IndexedCamelContext(CamelServiceIndex index) {
        this(index, false);
    }

    /**
     * Creates a context that is not initialized.
     *
     * @param index         The index of Camel's service files
     * @param scanClasspath Whether the type converter merges the type converter lists of the classpath with those of
     *                      the index
     */
    public IndexedCamelContext(CamelServiceIndex index, boolean scanClasspath) {
        super(false);
        this.index = index;
        this.scanClasspath = scanClasspath;
    }

    /**
     * @return The index of Camel's service files
     */
    public @Nullable CamelServiceIndex getIndex() {
        return index;
    }

    @Override
    protected FactoryFinderResolver createFactoryFinderResolver() {
        // called while the super constructor runs, before the index is set
        return new IndexedFactoryFinderResolver(this::getIndex);
    }

    @Override
    protected TypeConverter createTypeConverter() {
        return new IndexedTypeConverter(this::getIndex, scanClasspath, getCamelContextReference(), PluginHelper.getPackageScanClassResolver(this),
            getInjector(), isLoadTypeConverters(), isTypeConverterStatisticsEnabled());
    }
}
