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
package io.micronaut.camel.properties;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.PropertySource;
import org.apache.camel.CamelContext;
import org.apache.camel.Ordered;
import org.apache.camel.component.seda.SedaComponent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MicronautPropertiesSourceTest {

    @Test
    void readsListsAsCommaSeparatedValues() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("camel.test.items", List.of("a", "b")))) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());

            assertEquals("a,b", source.getProperty("camel.test.items"));
            Properties properties = source.loadProperties();
            assertEquals("a,b", properties.getProperty("camel.test.items"));
            assertEquals(Ordered.HIGHEST, source.getOrder());
        }
    }

    @Test
    void loadsTheRequestedPropertiesOutsideTheCamelNamespace() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "greeting.prefix", "Hello",
            "greeting.names", List.of("Fred", "Barney"),
            "farewell", "Bye",
            "camel.main.name", "greeter"))) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());

            Properties greeting = source.loadProperties(key -> key.startsWith("greeting."));
            assertEquals(Map.of("greeting.prefix", "Hello", "greeting.names", "Fred,Barney"), greeting);

            Properties all = source.loadProperties();
            assertEquals("Hello", all.getProperty("greeting.prefix"));
            assertEquals("Bye", all.getProperty("farewell"));
            assertEquals("greeter", all.getProperty("camel.main.name"));
        }
    }

    @Test
    void loadsTheValueThatWinsInTheEnvironment() {
        try (ApplicationContext context = ApplicationContext.builder()
            .properties(Map.of("greeting.prefix", "Hello"))
            .propertySources(PropertySource.of("override", Map.of("greeting.prefix", "Howdy"), 1000))
            .start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());

            String expected = context.getEnvironment().getRequiredProperty("greeting.prefix", String.class);
            assertEquals(expected, source.loadProperties(key -> key.equals("greeting.prefix")).getProperty("greeting.prefix"));
        }
    }

    @Test
    void loadsThePropertiesMicronautDerivesFromEnvironmentVariables() {
        PropertySource environmentVariables = PropertySource.of("test-env", Map.of(
                "GREETING_PREFIX", "Hi",
                "CAMEL_COMPONENT_SEDA_QUEUE_SIZE", "7"),
            PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE, PropertySource.Origin.of("test-env"));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(environmentVariables).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            assertEquals("Hi", source.getProperty("greeting.prefix"));

            assertEquals(Map.of("greeting.prefix", "Hi"), source.loadProperties(key -> key.startsWith("greeting.")));
            assertEquals("Hi", source.loadProperties().getProperty("greeting-prefix"));
            // the CAMEL_* variables get the names camel-main gives them, which know the option names
            Properties camel = source.loadProperties(key -> key.startsWith("camel.component.seda"));
            assertEquals(Map.of("camel.component.seda.queue-size", "7"), camel);
        }
    }

    @Test
    void readsAnEnvironmentVariableSourceAddedAfterALoad() {
        try (ApplicationContext context = ApplicationContext.run()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            assertTrue(source.loadProperties(key -> key.startsWith("late.")).isEmpty());

            context.getEnvironment().addPropertySource(PropertySource.of("late-env", Map.of("LATE_GREETING", "Hey"),
                PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE, PropertySource.Origin.of("late-env")));

            assertEquals(Map.of("late.greeting", "Hey"), source.loadProperties(key -> key.startsWith("late.")));
        }
    }

    @Test
    void camelOptionsFromACustomEnvironmentVariableSourceConfigureCamel() {
        PropertySource environmentVariables = PropertySource.of("custom-env", Map.of(
                "CAMEL_MAIN_NAME", "env-greeter",
                "CAMEL_MAIN_DESCRIPTION", "Configured from variables",
                "CAMEL_COMPONENT_SEDA_QUEUE_SIZE", "7"),
            PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE, PropertySource.Origin.of("custom-env"));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(environmentVariables).start()) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            assertEquals("env-greeter", camelContext.getName());
            assertEquals("Configured from variables", camelContext.getDescription());
            assertEquals(7, camelContext.getComponent("seda", SedaComponent.class).getQueueSize());
        }
    }

    @Test
    void loadsIndexedPropertiesAsTheListMicronautResolves() {
        PropertySource properties = PropertySource.of("application", Map.of(
            "greeting.names[0]", "Fred",
            "greeting.names[1]", "Barney",
            "greeting.people[0].name", "Wilma"));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(properties).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            assertEquals("Fred,Barney", source.getProperty("greeting.names"));

            assertEquals(Map.of("greeting.names", "Fred,Barney"), source.loadProperties(key -> key.startsWith("greeting.names")));
            // an index followed by more of the name has no single value, so it is kept as it is
            assertEquals(Map.of("greeting.people[0].name", "Wilma"), source.loadProperties(key -> key.startsWith("greeting.people")));
        }
    }

    @Test
    void onlyResolvesThePlaceholdersOfTheRequestedProperties() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "reports.url", "${missing.url}",
            "reports.name", "daily",
            "camel.main.name", "greeter"))) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());

            Properties camel = source.loadProperties(key -> key.startsWith("camel."));
            assertEquals(Map.of("camel.main.name", "greeter"), camel);
            assertEquals("daily", source.loadProperties(key -> key.equals("reports.name")).getProperty("reports.name"));
        }
    }
}
