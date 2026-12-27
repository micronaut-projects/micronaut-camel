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
package io.micronaut.camel.httpclient;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.spi.ExtendedPropertyConfigurerGetter;
import org.apache.camel.support.DefaultHeaderFilterStrategy;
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
 * The options of a {@code micronaut-http} endpoint are bound without reflection, as in a native image.
 */
@MicronautTest
class MicronautHttpEndpointConfigurerTest {

    @Inject
    CamelContext camelContext;

    @Test
    void theOptionsOfTheUriAreBound() {
        MicronautHttpEndpoint endpoint = assertInstanceOf(MicronautHttpEndpoint.class, camelContext.getEndpoint(
            "micronaut-http:inventory/stock?httpMethod=PUT&throwExceptionOnFailure=false&forwardCredentialHeaders=true&warehouse=north"));

        assertEquals("PUT", endpoint.getHttpMethod());
        assertFalse(endpoint.isThrowExceptionOnFailure());
        assertTrue(endpoint.isForwardCredentialHeaders());
        assertEquals("warehouse=north", endpoint.getQuery());
    }

    @Test
    void everyOptionIsBoundWithoutReflection() {
        MicronautHttpComponent component = camelContext.getComponent(MicronautHttpComponent.SCHEME, MicronautHttpComponent.class);
        MicronautHttpEndpoint endpoint = assertInstanceOf(MicronautHttpEndpoint.class,
            camelContext.getEndpoint("micronaut-http:inventory/reflection-free"));
        var strategy = new DefaultHeaderFilterStrategy();
        Map<String, Object> options = new HashMap<>(Map.of(
            "httpMethod", "DELETE",
            "throwExceptionOnFailure", "false",
            "forwardCredentialHeaders", "true",
            "lazyStartProducer", "true",
            "query", "a=b",
            "headerFilterStrategy", strategy));

        boolean bound = PropertyBindingSupport.build()
            .withCamelContext(camelContext)
            .withTarget(endpoint)
            .withProperties(options)
            .withConfigurer(component.getEndpointPropertyConfigurer())
            .withReflection(false)
            .withMandatory(true)
            .bind();

        assertTrue(bound);
        assertEquals("DELETE", endpoint.getHttpMethod());
        assertFalse(endpoint.isThrowExceptionOnFailure());
        assertTrue(endpoint.isForwardCredentialHeaders());
        assertTrue(endpoint.isLazyStartProducer());
        assertEquals("a=b", endpoint.getQuery());
        assertSame(strategy, endpoint.getHeaderFilterStrategy());
    }

    @Test
    void aNameInAnotherCaseOnlyMatchesWhenTheCaseIsIgnored() {
        var configurer = new MicronautHttpEndpointConfigurer();
        MicronautHttpEndpoint endpoint = assertInstanceOf(MicronautHttpEndpoint.class,
            camelContext.getEndpoint("micronaut-http:inventory/case?httpMethod=PUT"));

        assertFalse(configurer.configure(camelContext, endpoint, "HTTPMETHOD", "DELETE", false));
        assertEquals("PUT", endpoint.getHttpMethod());
        assertNull(configurer.getOptionType("HTTPMETHOD", false));
        assertNull(configurer.getOptionValue(endpoint, "HTTPMETHOD", false));

        assertTrue(configurer.configure(camelContext, endpoint, "HTTPMETHOD", "DELETE", true));
        assertEquals("DELETE", endpoint.getHttpMethod());
        assertEquals(String.class, configurer.getOptionType("HTTPMETHOD", true));
        assertEquals("DELETE", configurer.getOptionValue(endpoint, "HTTPMETHOD", true));
    }

    @Test
    void theConfigurerHasEverySetterOfTheEndpoint() {
        Set<String> setters = Arrays.stream(MicronautHttpEndpoint.class.getMethods())
            .filter(m -> m.getName().startsWith("set") && m.getParameterCount() == 1 && Modifier.isPublic(m.getModifiers()))
            .filter(m -> m.getDeclaringClass() == MicronautHttpEndpoint.class || m.getName().equals("setLazyStartProducer"))
            .map(Method::getName)
            .map(name -> name.substring(3).toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
        var configurer = (ExtendedPropertyConfigurerGetter) new MicronautHttpEndpointConfigurer();
        Set<String> options = configurer.getAllOptions(null).keySet().stream()
            .map(name -> name.toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());

        assertEquals(setters, options);
    }
}
