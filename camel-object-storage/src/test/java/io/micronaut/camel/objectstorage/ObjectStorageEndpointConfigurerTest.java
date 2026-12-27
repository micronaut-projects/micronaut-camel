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

import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import org.apache.camel.CamelContext;
import org.apache.camel.spi.ExtendedPropertyConfigurerGetter;
import org.apache.camel.support.PropertyBindingSupport;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The options of an {@code object-storage} endpoint are bound without reflection, as in a native image.
 */
@MicronautTest
@Property(name = "spec.name", value = "ObjectStorageProducerTest")
@Property(name = "micronaut.object-storage.local.files.path", value = "build/tmp/object-storage-configurer-test/files")
class ObjectStorageEndpointConfigurerTest {

    @Inject
    CamelContext camelContext;

    @Inject
    @Named("recording")
    ObjectStorageProducerTest.RecordingOperations recording;

    @Test
    void everyOptionIsBoundWithoutReflection() {
        ObjectStorageComponent component = camelContext.getComponent(ObjectStorageComponent.SCHEME, ObjectStorageComponent.class);
        ObjectStorageEndpoint endpoint = assertInstanceOf(ObjectStorageEndpoint.class,
            camelContext.getEndpoint("object-storage:files"));
        Map<String, Object> options = new HashMap<>(Map.of(
            "operation", "delete",
            "key", "reports/2026.txt",
            "streaming", "true",
            "lazyStartProducer", "true",
            "operations", recording));

        boolean bound = PropertyBindingSupport.build()
            .withCamelContext(camelContext)
            .withTarget(endpoint)
            .withProperties(options)
            .withConfigurer(component.getEndpointPropertyConfigurer())
            .withReflection(false)
            .withMandatory(true)
            .bind();

        assertTrue(bound);
        assertEquals(ObjectStorageOperation.DELETE, endpoint.getOperation());
        assertEquals("reports/2026.txt", endpoint.getKey());
        assertTrue(endpoint.isStreaming());
        assertTrue(endpoint.isLazyStartProducer());
        assertSame(recording, new ObjectStorageEndpointConfigurer().getOptionValue(endpoint, "operations", false));
    }

    @Test
    void aNameInAnotherCaseOnlyMatchesWhenTheCaseIsIgnored() {
        var configurer = new ObjectStorageEndpointConfigurer();
        ObjectStorageEndpoint endpoint = assertInstanceOf(ObjectStorageEndpoint.class,
            camelContext.getEndpoint("object-storage:files?key=case.txt"));

        assertFalse(configurer.configure(camelContext, endpoint, "KEY", "other.txt", false));
        assertEquals("case.txt", endpoint.getKey());
        assertNull(configurer.getOptionType("KEY", false));
        assertNull(configurer.getOptionValue(endpoint, "KEY", false));

        assertTrue(configurer.configure(camelContext, endpoint, "KEY", "other.txt", true));
        assertEquals("other.txt", endpoint.getKey());
        assertEquals(String.class, configurer.getOptionType("KEY", true));
        assertEquals("other.txt", configurer.getOptionValue(endpoint, "KEY", true));
    }

    @Test
    void theConfigurerHasEverySetterOfTheEndpoint() {
        Set<String> setters = Arrays.stream(ObjectStorageEndpoint.class.getMethods())
            .filter(m -> m.getName().startsWith("set") && m.getParameterCount() == 1 && Modifier.isPublic(m.getModifiers()))
            .filter(m -> m.getDeclaringClass() == ObjectStorageEndpoint.class || m.getName().equals("setLazyStartProducer"))
            .map(Method::getName)
            .map(name -> name.substring(3).toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
        var configurer = (ExtendedPropertyConfigurerGetter) new ObjectStorageEndpointConfigurer();
        Set<String> options = configurer.getAllOptions(null).keySet().stream()
            .map(name -> name.toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());

        assertEquals(setters, options);
    }
}
