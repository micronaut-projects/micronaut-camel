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
package io.micronaut.camel.objectstorage;

import io.micronaut.core.annotation.Internal;
import io.micronaut.objectstorage.ObjectStorageOperations;
import org.apache.camel.CamelContext;
import org.apache.camel.spi.ExtendedPropertyConfigurerGetter;
import org.apache.camel.spi.GeneratedPropertyConfigurer;
import org.apache.camel.support.component.PropertyConfigurerSupport;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Map;

/**
 * Binds the options of an {@code object-storage} endpoint without reflection, so that they also apply in a native
 * image, as the configurers that Camel generates for its own components bind theirs. The component returns it from
 * {@link ObjectStorageComponent#getEndpointPropertyConfigurer()}.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class ObjectStorageEndpointConfigurer extends PropertyConfigurerSupport
    implements GeneratedPropertyConfigurer, ExtendedPropertyConfigurerGetter {

    private static final Map<String, Object> OPTIONS = Map.of(
        "Key", String.class,
        "LazyStartProducer", boolean.class,
        "Operation", String.class,
        "Operations", ObjectStorageOperations.class,
        "Streaming", boolean.class);

    @Override
    public boolean configure(CamelContext camelContext, Object obj, String name, Object value, boolean ignoreCase) {
        ObjectStorageEndpoint target = (ObjectStorageEndpoint) obj;
        switch (key(name, ignoreCase)) {
            case "key" -> target.setKey(property(camelContext, String.class, value));
            case "lazystartproducer" -> target.setLazyStartProducer(property(camelContext, boolean.class, value));
            case "operation" -> target.setOperation(property(camelContext, String.class, value));
            case "operations" -> target.setOperations(property(camelContext, ObjectStorageOperations.class, value));
            case "streaming" -> target.setStreaming(property(camelContext, boolean.class, value));
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public Map<String, Object> getAllOptions(Object target) {
        return OPTIONS;
    }

    @Override
    public @Nullable Class<?> getOptionType(String name, boolean ignoreCase) {
        String key = key(name, ignoreCase);
        return OPTIONS.entrySet().stream()
            .filter(option -> key(option.getKey(), true).equals(key))
            .map(option -> (Class<?>) option.getValue())
            .findFirst()
            .orElse(null);
    }

    @Override
    public @Nullable Object getOptionValue(Object obj, String name, boolean ignoreCase) {
        ObjectStorageEndpoint target = (ObjectStorageEndpoint) obj;
        return switch (key(name, ignoreCase)) {
            case "key" -> target.getKey();
            case "lazystartproducer" -> target.isLazyStartProducer();
            case "operation" -> target.getOperation().name().toLowerCase(Locale.ROOT);
            case "operations" -> target.operationsOption();
            case "streaming" -> target.isStreaming();
            default -> null;
        };
    }

    /**
     * @return The key of an option name: any case of the name when the case is ignored, otherwise only the exact name
     * of an option, in camel case or as {@link #getAllOptions(Object)} lists it; another name has none
     */
    private static String key(String name, boolean ignoreCase) {
        String key = name.toLowerCase(Locale.ROOT);
        if (ignoreCase) {
            return key;
        }
        for (String option : OPTIONS.keySet()) {
            if (option.equals(name) || decapitalize(option).equals(name)) {
                return key;
            }
        }
        return "";
    }

    private static String decapitalize(String name) {
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
