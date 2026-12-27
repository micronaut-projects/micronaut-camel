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
package io.micronaut.camel.convert;

import io.micronaut.core.annotation.Internal;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelContextAware;
import org.apache.camel.Exchange;
import org.apache.camel.spi.TypeConverterLoader;
import org.apache.camel.spi.TypeConverterRegistry;
import org.apache.camel.support.SimpleTypeConverter;
import org.jspecify.annotations.Nullable;

/**
 * The base class of the type converter loaders that the annotation processor generates for classes
 * annotated with Camel's {@code @Converter}. Like the loaders that camel-package-maven-plugin
 * generates, a loader registers a {@link SimpleTypeConverter} per converter method, so Camel picks
 * the method for the source and target types. A loader is not itself a type converter.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public abstract class GeneratedTypeConverterLoader implements TypeConverterLoader {

    /**
     * Registers a converter method.
     *
     * @param registry  The registry
     * @param from      The source type
     * @param to        The target type
     * @param allowNull Whether the method can convert to {@code null}, as {@code @Converter(allowNull = true)}
     * @param index     The index of the method, passed to {@link #convert(int, Exchange, Object)}
     */
    protected final void addConverter(TypeConverterRegistry registry, Class<?> from, Class<?> to, boolean allowNull, int index) {
        add(registry, from, to, allowNull, index, false);
    }

    /**
     * Registers a converter method that needs the exchange, such as a Kotlin function whose exchange parameter is not
     * nullable: a value converted without an exchange is not converted by the method, which is not called.
     *
     * @param registry  The registry
     * @param from      The source type
     * @param to        The target type
     * @param allowNull Whether the method can convert to {@code null}, as {@code @Converter(allowNull = true)}
     * @param index     The index of the method, passed to {@link #convert(int, Exchange, Object)} with an exchange
     */
    protected final void addExchangeConverter(TypeConverterRegistry registry, Class<?> from, Class<?> to, boolean allowNull, int index) {
        add(registry, from, to, allowNull, index, true);
    }

    private void add(TypeConverterRegistry registry, Class<?> from, Class<?> to, boolean allowNull, int index, boolean exchangeRequired) {
        registry.addTypeConverter(to, from, new SimpleTypeConverter(allowNull, (type, exchange, value) -> {
            if (exchangeRequired && exchange == null) {
                // not converted: Camel tries the other converters
                return null;
            }
            Object answer = convert(index, exchange, value);
            // Camel tells a null that a converter allows from a missing conversion by Void
            return allowNull && answer == null ? Void.class : answer;
        }));
    }

    /**
     * Gives the Camel context of the registry to the instance whose methods convert, if it is {@link CamelContextAware},
     * as the type converter loaders that Camel generates do.
     *
     * @param converters The instance whose methods convert
     * @param registry   The registry
     */
    protected static void initialize(Object converters, TypeConverterRegistry registry) {
        CamelContext context = registry.getCamelContext();
        if (context != null) {
            CamelContextAware.trySetCamelContext(converters, context);
        }
    }

    /**
     * @param component  The component type of an array type
     * @param dimensions The dimensions of the array type
     * @return The array type, such as {@code byte[][]} for {@code byte} and 2
     */
    protected static Class<?> arrayType(Class<?> component, int dimensions) {
        Class<?> type = component;
        for (int i = 0; i < dimensions; i++) {
            type = type.arrayType();
        }
        return type;
    }

    /**
     * Converts a value with a converter method.
     *
     * @param index    The index of the method
     * @param exchange The exchange, if any
     * @param value    The value, of the source type of the method
     * @return The converted value, or {@code null}
     * @throws Exception if the converter method fails
     */
    // the converter methods declare the exceptions they throw, which can be any
    @SuppressWarnings("java:S112")
    protected abstract @Nullable Object convert(int index, @Nullable Exchange exchange, Object value) throws Exception;
}
