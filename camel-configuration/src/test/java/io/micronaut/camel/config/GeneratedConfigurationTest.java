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
package io.micronaut.camel.config;

import io.micronaut.camel.components.core.languages.SimpleLanguageConfiguration;
import io.micronaut.camel.components.jsonpath.JsonpathLanguageConfiguration;
import io.micronaut.camel.components.seda.SedaComponentConfiguration;
import io.micronaut.camel.components.xpath.XpathLanguageConfiguration;
import io.micronaut.camel.requires.RequiresCamelJsonpathLanguage;
import io.micronaut.camel.requires.RequiresCamelKafka;
import io.micronaut.camel.requires.RequiresCamelSeda;
import io.micronaut.camel.requires.RequiresCamelZipDeflaterDataFormat;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.component.seda.SedaComponent;
import org.apache.camel.jsonpath.JsonPathLanguage;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeneratedConfigurationTest {

    @Test
    void componentOptionsAreBoundAndAppliedByCamel() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", "GeneratedConfigurationTest",
            "camel.component.seda.queue-size", "42",
            "camel.component.seda.default-block-when-full", "true"))) {

            SedaComponentConfiguration configuration = context.getBean(SedaComponentConfiguration.class);
            assertEquals(42, configuration.getQueueSize());
            assertEquals(Boolean.TRUE, configuration.getDefaultBlockWhenFull());

            SedaComponent seda = context.getBean(CamelContext.class).getComponent("seda", SedaComponent.class);
            assertEquals(42, seda.getQueueSize());
            assertTrue(seda.isDefaultBlockWhenFull());
        }
    }

    @Test
    void configurationIsInactiveUntilAnOptionIsSet() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "GeneratedConfigurationTest"))) {
            assertFalse(context.containsBean(SedaComponentConfiguration.class));
            assertFalse(context.containsBean(CamelMainConfiguration.class));
        }
    }

    @Test
    void mainOptionsAreBound() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", "GeneratedConfigurationTest",
            "camel.main.name", "orders",
            "camel.main.shutdown-timeout", "5"))) {

            CamelMainConfiguration configuration = context.getBean(CamelMainConfiguration.class);
            assertEquals("orders", configuration.getName());
            assertEquals(5, configuration.getShutdownTimeout());
            assertEquals("orders", context.getBean(CamelContext.class).getName());
        }
    }

    @Test
    void requirementAnnotationsDependOnTheComponentBeingPresent() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "GeneratedConfigurationTest"))) {
            assertTrue(context.containsBean(SedaIntegration.class));
            // camel-kafka is not on the test classpath
            assertFalse(context.containsBean(KafkaIntegration.class));
        }
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", "GeneratedConfigurationTest",
            "camel.component.seda.enabled", "false"))) {
            assertFalse(context.containsBean(SedaIntegration.class));
        }
    }

    @Test
    void languageOptionsAreTheOnesCamelBinds() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", "GeneratedConfigurationTest",
            "camel.language.jsonpath.suppress-exceptions", "true",
            "camel.language.jsonpath.write-as-string", "true"))) {

            JsonpathLanguageConfiguration configuration = context.getBean(JsonpathLanguageConfiguration.class);
            assertEquals(Boolean.TRUE, configuration.getSuppressExceptions());
            assertEquals(Boolean.TRUE, configuration.getWriteAsString());

            // camel-main fails on an option the language does not have, so each one is applied
            JsonPathLanguage jsonPath = (JsonPathLanguage) context.getBean(CamelContext.class).resolveLanguage("jsonpath");
            assertTrue(jsonPath.isSuppressExceptions());
            assertTrue(jsonPath.isWriteAsString());
        }
        // the attributes of an expression in a route are not options of the language
        assertEquals(Set.of("SuppressExceptions", "AllowSimple", "AllowEasyPredicate", "WriteAsString", "UnpackArray", "Enabled"),
            properties(JsonpathLanguageConfiguration.class));
        assertEquals(Set.of("Saxon", "ThreadSafety", "LogNamespaces", "PreCompile", "Enabled"),
            properties(XpathLanguageConfiguration.class));
        assertEquals(Set.of("Enabled"), properties(SimpleLanguageConfiguration.class));
    }

    private static Set<String> properties(Class<?> configuration) {
        return Arrays.stream(configuration.getDeclaredMethods())
            .map(Method::getName)
            .filter(name -> name.startsWith("get"))
            .map(name -> name.substring(3))
            .collect(Collectors.toSet());
    }

    @Test
    void requirementAnnotationsFollowTheSwitchOfTheGroup() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", "GeneratedConfigurationTest",
            "camel.component.enabled", "false"))) {
            assertFalse(context.containsBean(SedaIntegration.class));
        }
        // the switch of the component wins over the switch of its group, as in camel-main
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", "GeneratedConfigurationTest",
            "camel.component.enabled", "false",
            "camel.component.seda.enabled", "true"))) {
            assertTrue(context.containsBean(SedaIntegration.class));
        }
    }

    @Test
    void everyRequirementOfABeanApplies() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "GeneratedConfigurationTest"))) {
            assertTrue(context.containsBean(SedaJsonpathIntegration.class));
        }
        // each switch removes the bean, so neither requirement replaces the other
        for (String property : List.of("camel.component.seda.enabled", "camel.language.jsonpath.enabled")) {
            try (ApplicationContext context = ApplicationContext.run(Map.of(
                "spec.name", "GeneratedConfigurationTest",
                property, "false"))) {
                assertFalse(context.containsBean(SedaJsonpathIntegration.class), property);
            }
        }
    }

    @Test
    void camelCaseExtensionsAreSwitchedInKebabCase() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "GeneratedConfigurationTest"))) {
            assertTrue(context.containsBean(ZipDeflaterIntegration.class));
        }
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", "GeneratedConfigurationTest",
            "camel.dataformat.zip-deflater.enabled", "false"))) {
            assertFalse(context.containsBean(ZipDeflaterIntegration.class));
        }
    }

    @Singleton
    @RequiresCamelSeda
    @Requires(property = "spec.name", value = "GeneratedConfigurationTest")
    static class SedaIntegration {
    }

    @Singleton
    @RequiresCamelSeda
    @RequiresCamelJsonpathLanguage
    @Requires(property = "spec.name", value = "GeneratedConfigurationTest")
    static class SedaJsonpathIntegration {
    }

    @Singleton
    @RequiresCamelZipDeflaterDataFormat
    @Requires(property = "spec.name", value = "GeneratedConfigurationTest")
    static class ZipDeflaterIntegration {
    }

    @Singleton
    @RequiresCamelKafka
    @Requires(property = "spec.name", value = "GeneratedConfigurationTest")
    static class KafkaIntegration {
    }
}
