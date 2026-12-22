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
package io.micronaut.camel.micrometer;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.camel.CamelContext;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.spi.PropertyConfigurer;
import org.apache.camel.support.PluginHelper;
import org.apache.camel.support.PropertyBindingSupport;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MicronautCamelMetricsServiceConfigurerTest {

    @Test
    void camelMainBindsTheOptionsWithoutReflection() throws Exception {
        try (CamelContext context = new DefaultCamelContext()) {
            // the resolver with which Camel Main looks up the configurer of the metrics service
            PropertyConfigurer configurer = PluginHelper.getBootstrapConfigurerResolver(context)
                .resolvePropertyConfigurer(MicronautCamelMetricsService.class.getName(), context);
            assertInstanceOf(MicronautCamelMetricsServiceConfigurer.class, configurer);
            MicronautCamelMetricsService metrics = new MicronautCamelMetricsService(SimpleMeterRegistry::new);
            Map<String, Object> options = new HashMap<>(Map.of(
                "enable-message-history", "true",
                "namingStrategy", "legacy",
                "route-policy-level", "route",
                "clearonreload", "false",
                "log-metrics-on-shutdown-filters", "camel.route.*"));

            boolean bound = PropertyBindingSupport.build()
                .withConfigurer(configurer)
                .withReflection(false)
                .withIgnoreCase(true)
                .bind(context, metrics, options);

            assertTrue(bound);
            assertTrue(options.isEmpty(), "every option is bound: " + options);
            assertTrue(metrics.isEnableMessageHistory());
            assertEquals("legacy", metrics.getNamingStrategy());
            assertEquals("route", metrics.getRoutePolicyLevel());
            assertFalse(metrics.isClearOnReload());
            assertEquals("camel.route.*", metrics.getLogMetricsOnShutdownFilters());
        }
    }

    @Test
    void theOptionsAreListedForCamelMain() {
        MicronautCamelMetricsServiceConfigurer configurer = new MicronautCamelMetricsServiceConfigurer();
        MicronautCamelMetricsService metrics = new MicronautCamelMetricsService(SimpleMeterRegistry::new);

        assertEquals(15, configurer.getAllOptions(metrics).size());
        assertEquals(boolean.class, configurer.getOptionType("enable-message-history", true));
        assertEquals(true, configurer.getOptionValue(metrics, "EnableRoutePolicy", true));
        assertEquals("all", configurer.getOptionValue(metrics, "routePolicyLevel", false));
    }

    @Test
    void everyOptionIsSetAndReadByItsName() throws Exception {
        MicronautCamelMetricsServiceConfigurer configurer = new MicronautCamelMetricsServiceConfigurer();
        MicronautCamelMetricsService metrics = new MicronautCamelMetricsService(SimpleMeterRegistry::new);
        try (CamelContext context = new DefaultCamelContext()) {
            for (Map.Entry<String, Object> option : configurer.getAllOptions(metrics).entrySet()) {
                String name = option.getKey();
                // the opposite of each default, and a text of its own for each text
                Object value = option.getValue() == boolean.class
                    ? !((Boolean) configurer.getOptionValue(metrics, name, false))
                    : name.toLowerCase(Locale.ROOT);

                assertTrue(configurer.configure(context, metrics, name, value, false), name);
                assertEquals(value, configurer.getOptionValue(metrics, name, false), name);
                assertEquals(option.getValue(), configurer.getOptionType(name, false), name);
            }
            assertFalse(configurer.configure(context, metrics, "unknown", "x", true));
        }
    }

    @Test
    void aNameInAnotherCaseOnlyMatchesWhenTheCaseIsIgnored() throws Exception {
        MicronautCamelMetricsServiceConfigurer configurer = new MicronautCamelMetricsServiceConfigurer();
        MicronautCamelMetricsService metrics = new MicronautCamelMetricsService(SimpleMeterRegistry::new);
        String name = "rOuTePoLiCyLeVeL";
        try (CamelContext context = new DefaultCamelContext()) {
            assertFalse(configurer.configure(context, metrics, name, "route", false));
            assertEquals("all", metrics.getRoutePolicyLevel());
            assertNull(configurer.getOptionType(name, false));
            assertNull(configurer.getOptionValue(metrics, name, false));

            assertTrue(configurer.configure(context, metrics, name, "route", true));
            assertEquals("route", metrics.getRoutePolicyLevel());
            assertEquals(String.class, configurer.getOptionType(name, true));
            assertEquals("route", configurer.getOptionValue(metrics, name, true));
        }
    }
}
