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
import io.micronaut.context.env.EnvironmentPropertySource;
import io.micronaut.context.env.MapPropertySource;
import io.micronaut.context.env.PropertySource;
import org.apache.camel.CamelContext;
import org.apache.camel.Ordered;
import org.apache.camel.component.seda.SedaComponent;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
            assertEquals("Hi", source.loadProperties(key -> key.equals("greeting-prefix")).getProperty("greeting-prefix"));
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

    @Test
    void readsTheVariablesAddedToASourceThatIsRegisteredAgain() {
        Map<String, Object> values = new HashMap<>(Map.of("FIRST_GREETING", "Hi"));
        PropertySource variables = variables("mutable-env", values, 0);
        try (ApplicationContext context = ApplicationContext.builder().propertySources(variables).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            Predicate<String> greetings = key -> key.startsWith("first.") || key.startsWith("second.");
            assertEquals(Map.of("first.greeting", "Hi"), source.loadProperties(greetings));

            values.put("SECOND_GREETING", "Hello");
            context.getEnvironment().addPropertySource(variables);

            assertEquals("Hello", source.getProperty("second.greeting"));
            assertEquals(Map.of("first.greeting", "Hi", "second.greeting", "Hello"), source.loadProperties(greetings));
        }
    }

    @Test
    void forgetsTheVariablesARefreshedSourceNoLongerHas() {
        Map<String, Object> values = new HashMap<>(Map.of("FIRST_GREETING", "Hi"));
        PropertySource variables = variables("mutable-env", values, 0);
        try (ApplicationContext context = ApplicationContext.builder().propertySources(variables).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            Predicate<String> greetings = key -> key.startsWith("first.") || key.startsWith("second.");
            assertEquals(Map.of("first.greeting", "Hi"), source.loadProperties(greetings));
            assertTrue(source.cachedVariables().contains("FIRST_GREETING"));

            values.remove("FIRST_GREETING");
            values.put("SECOND_GREETING", "Hello");
            context.getEnvironment().addPropertySource(variables);

            assertEquals(Map.of("second.greeting", "Hello"), source.loadProperties(greetings));
            assertFalse(source.cachedVariables().contains("FIRST_GREETING"));
            assertTrue(source.cachedVariables().contains("SECOND_GREETING"));
        }
    }

    @Test
    void loadsACamelVariableThatASourceOverridesInTheProcessEnvironment() {
        assertEquals("from-process", System.getenv("CAMEL_MICRONAUT_TEST_GREETING"), "set by the test task");
        PropertySource variables = variables("custom-env", Map.of("CAMEL_MICRONAUT_TEST_GREETING", "from-custom"),
            EnvironmentPropertySource.POSITION + 1);
        try (ApplicationContext context = ApplicationContext.builder().propertySources(variables).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            assertEquals("from-custom", source.getProperty("camel.micronaut.test.greeting"));

            assertEquals(Map.of("camel.micronaut.test.greeting", "from-custom"),
                source.loadProperties(key -> key.startsWith("camel.micronaut.")));
        }
    }

    @Test
    void loadsCamelVariablesThatEndInPortFromASource() {
        PropertySource variables = variables("custom-env", Map.of("CAMEL_SERVER_PORT", "8089"), 0);
        try (ApplicationContext context = ApplicationContext.builder().propertySources(variables).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());

            assertEquals(Map.of("camel.server.port", "8089"), source.loadProperties(key -> key.startsWith("camel.server.")));
        }
    }

    @Test
    void loadsAnIndexedPropertyWhenOnlyTheIndexedNameIsRequested() {
        PropertySource properties = PropertySource.of("application", Map.of(
            "greeting.names[0]", "Fred",
            "greeting.names[1]", "Barney"));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(properties).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            assertEquals("Fred", source.getProperty("greeting.names[0]"));

            assertEquals(Map.of("greeting.names[0]", "Fred"), source.loadProperties(key -> key.equals("greeting.names[0]")));
            // a filter that accepts both names gets the list only, as camel-main cannot bind both
            assertEquals(Map.of("greeting.names", "Fred,Barney"), source.loadProperties(key -> key.startsWith("greeting.")));
        }
    }

    @Test
    void doesNotListThePropertiesOfEnvironmentVariables() {
        PropertySource variables = variables("custom-env", Map.of(
            "PAYMENTS_API_TOKEN", "s3cr3t",
            "GREETING_PREFIX", "Hi"), 0);
        PropertySource application = PropertySource.of("application", Map.of(
            "greeting.prefix", "Hello",
            "greeting.suffix", "!"));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(variables, application).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());

            Properties listed = source.loadProperties();
            assertFalse(listed.containsValue("s3cr3t"), "the variables are not listed");
            assertFalse(listed.containsKey("payments.api.token"));
            assertFalse(listed.containsKey("greeting-prefix"));
            // a property of a file is listed, with the value that wins in the environment
            String prefix = context.getEnvironment().getRequiredProperty("greeting.prefix", String.class);
            assertEquals(prefix, listed.getProperty("greeting.prefix"));
            assertEquals("!", listed.getProperty("greeting.suffix"));

            // the variables are still resolved by name and loaded when a filter asks for them
            assertEquals("s3cr3t", source.getProperty("payments.api.token"));
            assertEquals(Map.of("payments.api.token", "s3cr3t"), source.loadProperties(key -> key.equals("payments.api.token")));
        }
    }

    @Test
    void doesNotListSensitivePropertiesNorValuesWithPlaceholders() {
        PropertySource variables = variables("custom-env", Map.of("PAYMENTS_API_TOKEN", "s3cr3t"), 0);
        PropertySource application = PropertySource.of("application", Map.of(
            "greeting.prefix", "Hello",
            "payments.token-copy", "${payments.api.token}",
            "payments.tokens", List.of("plain", "${payments.api.token}"),
            "datasource.password", "hunter2"));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(variables, application).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());

            Properties listed = source.loadProperties();
            assertFalse(listed.containsValue("s3cr3t"), "a placeholder is not resolved in a bulk listing");
            assertFalse(listed.toString().contains("s3cr3t"));
            assertFalse(listed.containsKey("payments.token-copy"));
            assertFalse(listed.containsKey("payments.tokens"));
            assertFalse(listed.containsKey("datasource.password"), "a sensitive property is not listed");
            assertEquals("Hello", listed.getProperty("greeting.prefix"));

            // they are still resolved by name and loaded when a filter asks for them
            assertEquals("s3cr3t", source.getProperty("payments.token-copy"));
            assertEquals("hunter2", source.getProperty("datasource.password"));
            assertEquals(Map.of("datasource.password", "hunter2"), source.loadProperties(key -> key.equals("datasource.password")));
        }
    }

    @Test
    void doesNotListCollectionsThatHoldCredentials() {
        PropertySource variables = variables("custom-env", Map.of("PAYMENTS_API_TOKEN", "s3cr3t"), 0);
        PropertySource application = PropertySource.of("application", Map.of(
            "greeting.names", List.of("Fred", "Barney"),
            "clients", List.of(Map.of("id", "web", "secret", "hunter2")),
            "copies", List.of(List.of(Map.of("value", "${payments.api.token}")))));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(variables, application).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());

            Properties listed = source.loadProperties();
            assertFalse(listed.toString().contains("hunter2"), "a sensitive key in a nested map is not listed");
            assertFalse(listed.toString().contains("s3cr3t"), "a nested placeholder is not resolved");
            assertFalse(listed.containsKey("clients"));
            assertFalse(listed.containsKey("copies"));
            assertEquals("Fred,Barney", listed.getProperty("greeting.names"));
        }
    }

    @Test
    void doesNotListMapOptionsThatHoldCredentials() {
        PropertySource variables = variables("custom-env", Map.of("PAYMENTS_API_TOKEN", "s3cr3t"), 0);
        PropertySource application = PropertySource.of("application", Map.of(
            "camel.main.global-options.secret-key", "hunter2",
            "camel.main.global-options.region", "eu",
            "camel.rest.api-properties.title", "${payments.api.token}"));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(variables, application).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());

            Properties listed = source.loadProperties();
            assertFalse(listed.toString().contains("hunter2"), "a sensitive map entry is not listed");
            assertFalse(listed.toString().contains("s3cr3t"), "a map option with a placeholder is not listed");
            assertEquals("eu", listed.getProperty("camel.main.global-options[region]"));

            // camel-main still binds them with a filter
            Properties camel = source.loadProperties(key -> key.startsWith("camel."));
            assertEquals("hunter2", camel.getProperty("camel.main.global-options[secret-key]"));
            assertEquals("s3cr3t", camel.getProperty("camel.rest.api-properties[title]"));
        }
    }

    @Test
    void loadsAListWhoseNameIsAlsoThatOfAnEnvironmentVariable() {
        for (int order : new int[] {-1000, 1000}) {
            PropertySource variables = variables("custom-env", Map.of("GREETING_NAMES", "Wilma,Betty"), order);
            PropertySource application = PropertySource.of("application", Map.of(
                "greeting.names[0]", "Fred",
                "greeting.names[1]", "Barney"));
            try (ApplicationContext context = ApplicationContext.builder().propertySources(variables, application).start()) {
                MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());

                // the list and its indexed names are kept whichever source comes first
                Properties greeting = source.loadProperties(key -> key.startsWith("greeting."));
                assertEquals(Set.of("greeting.names"), greeting.stringPropertyNames());
                assertTrue(source.loadProperties(key -> key.equals("greeting.names[1]")).containsKey("greeting.names[1]")
                    || context.getEnvironment().getProperty("greeting.names[1]", String.class).isEmpty());
            }
        }
    }

    private static PropertySource variables(String name, Map<String, Object> values, int order) {
        return new MapPropertySource(name, values) {
            @Override
            public PropertyConvention getConvention() {
                return PropertyConvention.ENVIRONMENT_VARIABLE;
            }

            @Override
            public int getOrder() {
                return order;
            }
        };
    }
}
