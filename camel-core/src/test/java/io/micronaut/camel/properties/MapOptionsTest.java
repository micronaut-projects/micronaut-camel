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
import io.micronaut.context.env.Environment;
import io.micronaut.context.env.PropertyPlaceholderResolver;
import io.micronaut.context.env.PropertySource;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.apache.camel.CamelContext;
import org.apache.camel.spi.ThreadPoolProfile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MapOptionsTest {

    @Test
    void mapOptionsAreBoundFromNestedConfiguration() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "camel.threadpool.config.big-pool.pool-size", "7",
            "camel.threadpool.config.big-pool.max-pool-size", "9",
            "camel.rest.api-properties.api.title", "Orders",
            "camel.main.global-options.greeting", "hello"))) {

            CamelContext camelContext = context.getBean(CamelContext.class);
            ThreadPoolProfile profile = camelContext.getExecutorServiceManager().getThreadPoolProfile("big-pool");
            assertNotNull(profile);
            assertEquals(7, profile.getPoolSize());
            assertEquals(9, profile.getMaxPoolSize());
            assertEquals("Orders", camelContext.getRestConfiguration().getApiProperties().get("api.title"));
            assertEquals("hello", camelContext.getGlobalOptions().get("greeting"));
        }
    }

    @Test
    void camelCaseKeysAndCamelsOwnSyntaxAreBound() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "camel.threadpool.config.smallPool.poolSize", "2",
            "camel.rest.apiProperties.api.version", "2.0",
            "camel.rest.cors-headers[Access-Control-Max-Age]", "3600",
            "camel.threadpool.config[tiny].pool-size", "1"))) {

            CamelContext camelContext = context.getBean(CamelContext.class);
            ThreadPoolProfile profile = camelContext.getExecutorServiceManager().getThreadPoolProfile("smallPool");
            assertNotNull(profile);
            assertEquals(2, profile.getPoolSize());
            assertEquals("2.0", camelContext.getRestConfiguration().getApiProperties().get("api.version"));
            assertEquals("3600", camelContext.getRestConfiguration().getCorsHeaders().get("Access-Control-Max-Age"));
            ThreadPoolProfile tiny = camelContext.getExecutorServiceManager().getThreadPoolProfile("tiny");
            assertNotNull(tiny);
            assertEquals(1, tiny.getPoolSize());
        }
    }

    @Test
    void theEntryOfTheHigherPriorityPropertySourceWinsWhateverItsForm() {
        // kebab case and camel case
        assertEquals(Map.of("camel.rest.api-properties[api.title]", "high"), mapOptions(
            Map.of("camel.rest.api-properties.api.title", "low"), Map.of("camel.rest.apiProperties.api.title", "high")));
        assertEquals(Map.of("camel.rest.api-properties[api.title]", "high"), mapOptions(
            Map.of("camel.rest.apiProperties.api.title", "low"), Map.of("camel.rest.api-properties.api.title", "high")));
        // Camel's option[key] syntax and the dotted form
        assertEquals(Map.of("camel.rest.api-properties[api.title]", "high"), mapOptions(
            Map.of("camel.rest.api-properties[api.title]", "low"), Map.of("camel.rest.api-properties.api.title", "high")));
        assertEquals(Map.of("camel.rest.api-properties[api.title]", "high"), mapOptions(
            Map.of("camel.rest.api-properties.api.title", "low"), Map.of("camel.rest.apiProperties[api.title]", "high")));
        // the settings of a thread pool profile, in any case, give one entry each
        assertEquals(Map.of("camel.threadpool.config[pool].pool-size", "5"), mapOptions(
            Map.of("camel.threadpool.config.pool.pool-size", "1"), Map.of("camel.threadpool.config.pool.poolSize", "5")));
        assertEquals(Map.of("camel.threadpool.config[pool].pool-size", "5"), mapOptions(
            Map.of("camel.threadpool.config[pool].pool-size", "1"), Map.of("camel.threadpool.config.pool.pool-size", "5")));
    }

    @Test
    void withinAPropertySourceCamelsSyntaxWinsOverTheDottedForm() {
        assertEquals(Map.of("camel.rest.api-properties[api.title]", "bracketed"), mapOptions(
            Map.of("camel.rest.api-properties.api.title", "dotted", "camel.rest.api-properties[api.title]", "bracketed"), Map.of()));
        assertEquals(Map.of("camel.rest.api-properties[api.title]", "kebab"), mapOptions(
            Map.of("camel.rest.apiProperties.api.title", "camel", "camel.rest.api-properties.api.title", "kebab"), Map.of()));
    }

    @Test
    void kebabCaseWinsForTheSettingsOfAGroupWhateverTheirOrder() {
        String kebab = "camel.threadpool.config.bulk.pool-size";
        String camel = "camel.threadpool.config.bulk.poolSize";
        Map<String, String> expected = Map.of("camel.threadpool.config[bulk].pool-size", "kebab");

        assertEquals(expected, mapOptions(ordered(kebab, "kebab", camel, "camel"), Map.of()));
        assertEquals(expected, mapOptions(ordered(camel, "camel", kebab, "kebab"), Map.of()));
        // neither is in kebab case: still the same one
        assertEquals(mapOptions(ordered("camel.threadpool.config.bulk.max-poolSize", "1", "camel.threadpool.config.bulk.maxPool-size", "2"), Map.of()),
            mapOptions(ordered("camel.threadpool.config.bulk.maxPool-size", "2", "camel.threadpool.config.bulk.max-poolSize", "1"), Map.of()));
    }

    @Test
    void keysThatOnlyDifferByTheirCaseKeepTheirValues() {
        assertEquals(Map.of("camel.rest.cors-headers[X-Name]", "upper", "camel.rest.cors-headers[x-name]", "lower"), mapOptions(
            Map.of("camel.rest.cors-headers.X-Name", "upper"), Map.of("camel.rest.cors-headers.x-name", "lower")));
    }

    @Test
    void aPropertySourceAddedAfterStartupWinsAsInMicronaut() {
        for (String name : List.of("camel.rest.api-properties.api.title", "camel.rest.apiProperties.api.title")) {
            try (ApplicationContext context = ApplicationContext.builder()
                .propertySources(PropertySource.of("app", Map.of("camel.rest.api-properties.api.title", "Orders"), 1000))
                .start()) {
                MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
                assertEquals("Orders", restOptions(source).getProperty("camel.rest.api-properties[api.title]"));

                context.getEnvironment().addPropertySource(PropertySource.of("added", Map.of(name, "Payments"), 0));

                assertEquals("Payments", context.getEnvironment().getProperty("camel.rest.api-properties.api.title", String.class).orElseThrow());
                assertEquals("Payments", restOptions(source).getProperty("camel.rest.api-properties[api.title]"), name);
            }
        }
    }

    @Test
    void aPropertySourceAddedAfterStartupWinsInAnyFormUntilARefresh() {
        String entry = "camel.rest.api-properties[api.title]";
        List<String> names = List.of("camel.rest.api-properties[api.title]", "camel.rest.apiProperties[api.title]",
            "camel.rest.api-properties.api.title", "camel.rest.apiProperties.api.title");
        for (String configured : names) {
            for (String added : names) {
                String forms = configured + " then " + added;
                try (ApplicationContext context = ApplicationContext.builder()
                    .propertySources(PropertySource.of("app", Map.of(configured, "Orders"), 1000))
                    .start()) {
                    MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
                    assertEquals("Orders", restOptions(source).getProperty(entry));

                    context.getEnvironment().addPropertySource(PropertySource.of("added", Map.of(added, "Payments"), 0));
                    // a bulk listing sees the new value too, and does not change what a load sees
                    assertEquals("Payments", source.loadProperties().getProperty(entry), forms);
                    assertEquals("Payments", restOptions(source).getProperty(entry), forms);
                    assertEquals("Payments", restOptions(source).getProperty(entry), forms);

                    // a refresh applies all the property sources by order again
                    context.getEnvironment().refresh();
                    assertEquals("Orders", restOptions(source).getProperty(entry), forms);
                }
            }
        }
    }

    @Test
    void thePropertySourceAddedLastWinsWhenNothingIsReadInBetween() {
        String entry = "camel.rest.api-properties[api.title]";
        List<String> names = List.of("camel.rest.api-properties[api.title]", "camel.rest.apiProperties[api.title]",
            "camel.rest.api-properties.api.title", "camel.rest.apiProperties.api.title");
        for (String first : names) {
            for (String second : names) {
                String forms = first + " then " + second;
                try (ApplicationContext context = ApplicationContext.builder()
                    .propertySources(PropertySource.of("app", Map.of("app.name", "orders"), 0)).start()) {
                    MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
                    assertFalse(restOptions(source).containsKey(entry));

                    context.getEnvironment().addPropertySource(PropertySource.of("first", Map.of(first, "Orders"), 1000));
                    context.getEnvironment().addPropertySource(PropertySource.of("second", Map.of(second, "Payments"), 0));

                    assertEquals("Payments", restOptions(source).getProperty(entry), forms);
                    assertEquals("Payments", restOptions(source).getProperty(entry), forms);

                    context.getEnvironment().refresh();
                    assertEquals("Orders", restOptions(source).getProperty(entry), forms);
                }
            }
        }
    }

    @Test
    void aPropertySourceThatReplacesAnotherWinsOverThoseAddedBefore() {
        String bracket = "camel.rest.api-properties[api.title]";
        String dotted = "camel.rest.api-properties.api.title";
        for (boolean bracketAdded : new boolean[] {true, false}) {
            String added = bracketAdded ? bracket : dotted;
            String replaced = bracketAdded ? dotted : bracket;
            try (ApplicationContext context = ApplicationContext.builder()
                .propertySources(PropertySource.of("app", Map.of(replaced, "Orders"), 0)).start()) {
                MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
                assertEquals("Orders", restOptions(source).getProperty(bracket));

                context.getEnvironment().addPropertySource(PropertySource.of("override", Map.of(added, "Payments"), 1000));
                assertEquals("Payments", restOptions(source).getProperty(bracket));

                context.getEnvironment().addPropertySource(PropertySource.of("app", Map.of(replaced, "Invoices"), 0));
                assertEquals("Invoices", restOptions(source).getProperty(bracket));
                assertEquals("Invoices", restOptions(source).getProperty(bracket));

                context.getEnvironment().refresh();
                assertEquals("Payments", restOptions(source).getProperty(bracket));
            }
        }
    }

    @Test
    void theRandomValueOfANameInTwoFormsIsThatOfMicronaut() {
        for (boolean kebabLast : new boolean[] {true, false}) {
            Map<String, Object> properties = kebabLast
                ? ordered("camel.rest.apiProperties.id", "camel", "camel.rest.api-properties.id", "${random.uuid}")
                : ordered("camel.rest.api-properties.id", "${random.uuid}", "camel.rest.apiProperties.id", "camel");
            try (ApplicationContext context = ApplicationContext.builder()
                .propertySources(PropertySource.of("app", properties, 0)).start()) {
                MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
                String id = restOptions(source).getProperty("camel.rest.api-properties[id]");
                assertEquals(36, id.length());
                assertEquals(id, restOptions(source).getProperty("camel.rest.api-properties[id]"));
                // Micronaut has the value of the last form, and Camel that of the kebab case one
                assertEquals(kebabLast ? id : "camel", context.getEnvironment().getProperty("camel.rest.api-properties.id", String.class).orElseThrow());
            }
        }
    }

    @Test
    void onlyTheRandomPlaceholdersOfAValueKeepTheirValue() {
        for (String random : List.of("${random.uuid}", "${ RANDOM.uuid }", "${random.uuid:none}", "${random.uuid:`a:b`}", "${app.id:random.uuid:none}")) {
            // Micronaut has the value of the last form, so the one of Camel is resolved from its text
            Map<String, Object> properties = ordered("camel.rest.api-properties.id", "${app.region}/" + random, "camel.rest.apiProperties.id", "camel");
            try (ApplicationContext context = ApplicationContext.builder().propertySources(
                PropertySource.of("app", properties, 0), PropertySource.of("region", Map.of("app.region", "eu"), 0)).start()) {
                MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
                String[] first = restOptions(source).getProperty("camel.rest.api-properties[id]").split("/");
                assertEquals("eu", first[0]);
                assertEquals(36, first[1].length(), random);

                context.getEnvironment().addPropertySource(PropertySource.of("moved", Map.of("app.region", "us"), 100));

                assertEquals("us/" + first[1], restOptions(source).getProperty("camel.rest.api-properties[id]"), random);

                context.getEnvironment().addPropertySource(PropertySource.of("identified", Map.of("app.id", "7"), 100));

                assertEquals("us/" + (random.contains("app.id") ? "7" : first[1]), restOptions(source).getProperty("camel.rest.api-properties[id]"), random);
            }
        }
    }

    @Test
    void aRandomExpressionIsOnlyEvaluatedWhenThoseBeforeItHaveNoValue() {
        // Micronaut has the value of the last form, so the one of Camel is resolved from its text
        Map<String, Object> properties = ordered("camel.rest.api-properties.port", "${app.port:random.unsupported:8080}", "camel.rest.apiProperties.port", "camel");
        properties.putAll(ordered("camel.rest.api-properties.id", "${app.id:random.uuid:none}", "camel.rest.apiProperties.id", "camel"));
        PropertySource identified = PropertySource.of("identified", Map.of("app.id", "7"), 0);
        try (ApplicationContext context = ApplicationContext.builder().propertySources(
            PropertySource.of("app", properties, 0), PropertySource.of("port", Map.of("app.port", "9090"), 0), identified).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            // an evaluation of the unsupported expression would fail
            assertEquals("9090", restOptions(source).getProperty("camel.rest.api-properties[port]"));
            assertEquals("7", restOptions(source).getProperty("camel.rest.api-properties[id]"));

            context.getEnvironment().removePropertySource(identified);
            context.getEnvironment().refresh();

            String id = restOptions(source).getProperty("camel.rest.api-properties[id]");
            assertEquals(36, id.length(), id);
            assertEquals(id, restOptions(source).getProperty("camel.rest.api-properties[id]"));
        }
    }

    @Test
    void aValueWithoutARandomExpressionIsResolvedOnce() {
        // Micronaut has the value of the last form, so the one of Camel is resolved from its text
        Map<String, Object> properties = ordered("camel.rest.api-properties.region", "${app.region:none}", "camel.rest.apiProperties.region", "camel");
        properties.put("app.region", "eu");
        try (ApplicationContext context = ApplicationContext.builder().propertySources(PropertySource.of("app", properties, 0)).start()) {
            Environment environment = context.getEnvironment();
            List<String> resolved = new ArrayList<>();
            PropertyPlaceholderResolver resolver = text -> {
                resolved.add(text);
                return environment.getPlaceholderResolver().resolvePlaceholders(text);
            };
            Environment recording = (Environment) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Environment.class},
                (proxy, method, arguments) -> method.getName().equals("getPlaceholderResolver") ? resolver : method.invoke(environment, arguments));

            assertEquals("eu", restOptions(new MicronautPropertiesSource(recording)).getProperty("camel.rest.api-properties[region]"));
            assertEquals(List.of("${app.region:none}"), resolved);
        }
    }

    @Test
    void concurrentLoadsGetTheSameRandomValue() throws Exception {
        int threads = 8;
        // Micronaut has the value of the last form, so the one of Camel is resolved from its text
        Map<String, Object> properties = ordered("camel.rest.api-properties.id", "${random.uuid}", "camel.rest.apiProperties.id", "camel");
        try (ExecutorService executor = Executors.newFixedThreadPool(threads);
             ApplicationContext context = ApplicationContext.builder().propertySources(PropertySource.of("app", properties, 0)).start()) {
            for (int round = 0; round < 50; round++) {
                MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
                CyclicBarrier start = new CyclicBarrier(threads);
                Callable<String> load = () -> {
                    start.await(10, TimeUnit.SECONDS);
                    return restOptions(source).getProperty("camel.rest.api-properties[id]");
                };
                Set<String> ids = new HashSet<>();
                for (Future<String> id : executor.invokeAll(Collections.nCopies(threads, load))) {
                    ids.add(id.get());
                }
                assertEquals(1, ids.size(), "round " + round);
            }
        }
    }

    @Test
    void aDefaultValueThatLooksLikeARandomExpressionIsKeptAsInMicronaut() {
        for (String text : List.of("${app.id:random.uuid}", "${app.id:app.other:random.uuid}", "${app.id:`random.uuid:none`}",
            "${app.id:`urn:random.uuid:value`}", "${app.id:random.uuid:`urn:value`}")) {
            // Micronaut has the value of the last form, so the one of Camel is resolved from its text
            Map<String, Object> properties = ordered("camel.rest.api-properties.id", text, "camel.rest.apiProperties.id", "camel");
            properties.put("app.text", text);
            try (ApplicationContext context = ApplicationContext.builder().propertySources(PropertySource.of("app", properties, 0)).start()) {
                String expected = context.getEnvironment().getProperty("app.text", String.class).orElseThrow();
                assertTrue(expected.startsWith("random.uuid") || expected.startsWith("urn:"), expected);
                assertEquals(expected, restOptions(new MicronautPropertiesSource(context.getEnvironment())).getProperty("camel.rest.api-properties[id]"));
            }
        }
    }

    @Test
    void randomValuesAreThoseOfMicronautAndStayTheSame() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "camel.main.global-options.instance-id", "${random.uuid}",
            // two forms of a name, for which Micronaut has one value
            "camel.rest.api-properties.id", "${random.uuid}",
            "camel.rest.apiProperties.id", "camel"))) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            Properties first = source.loadProperties(name -> name.startsWith("camel."));
            Properties second = source.loadProperties(name -> name.startsWith("camel."));

            assertEquals(context.getEnvironment().getProperty("camel.main.global-options.instance-id", String.class).orElseThrow(),
                first.getProperty("camel.main.global-options[instance-id]"));
            assertEquals(values(first), values(second));
            assertEquals(36, first.getProperty("camel.rest.api-properties[id]").length());
            assertEquals(first.getProperty("camel.main.global-options[instance-id]"),
                context.getBean(CamelContext.class).getGlobalOptions().get("instance-id"));
        }
    }

    @Test
    void anOptionCanBeSetAsAWhole() {
        try (ApplicationContext context = ApplicationContext.builder()
            .properties(Map.of("camel.rest.api-properties", "#bean:restProperties"))
            .build()) {
            context.registerSingleton(Map.class, Map.of("api.title", "From a bean"), Qualifiers.byName("restProperties"));
            context.start();

            assertEquals("From a bean", context.getBean(CamelContext.class).getRestConfiguration().getApiProperties().get("api.title"));
        }
    }

    @Test
    void anEntryIsNotListedWhenAPropertySourceThatSetsItMayHoldCredentials() {
        try (ApplicationContext context = ApplicationContext.builder().propertySources(
            PropertySource.of("low", Map.of("app.secret", "s3cret", "camel.main.global-options.greeting", "${app.secret}"), 0),
            PropertySource.of("high", Map.of("camel.main.global-options.greeting", "hello", "camel.main.global-options.name", "Fred"), 1000)).start()) {
            Properties listed = new MicronautPropertiesSource(context.getEnvironment()).loadProperties();
            assertFalse(listed.containsKey("camel.main.global-options[greeting]"));
            assertEquals("Fred", listed.getProperty("camel.main.global-options[name]"));
        }
    }

    @Test
    void thePlaceholdersOfTheEntriesAreResolved() {
        assertEquals(Map.of("camel.rest.api-properties[api.title]", "Orders", "camel.threadpool.config[pool].pool-size", "4"), mapOptions(
            Map.of("app.name", "Orders", "app.threads", "4", "camel.rest.api-properties.api.title", "${app.name}",
                "camel.threadpool.config[pool].poolSize", "${app.threads}"), Map.of()));
    }

    @Test
    void flatEntriesInCamelsSyntaxKeepTheirKeys() {
        assertEquals(Map.of(
                "camel.rest.api-properties[api.title]", "Orders",
                "camel.rest.cors-headers[Access-Control-Max-Age]", "3600",
                "camel.rest.validation-levels[400]", "WARN",
                "camel.main.global-options[0]", "zero"),
            mapOptions(Map.of(
                "camel.rest.api-properties[api.title]", "Orders",
                "camel.rest.cors-headers[Access-Control-Max-Age]", "3600",
                "camel.rest.validation-levels[400]", "WARN",
                "camel.main.global-options[0]", "zero"), Map.of()));
    }

    @Test
    void systemPropertiesOverrideTheMapEntriesOfTheConfigurationFile() {
        Map<String, String> systemProperties = Map.of(
            "camel.rest.apiProperties.api.title", "From a system property",
            "camel.threadpool.config.file-pool.poolSize", "4");
        Map<String, String> originals = new HashMap<>();
        systemProperties.forEach((name, value) -> originals.put(name, System.setProperty(name, value)));
        try (ApplicationContext context = ApplicationContext.run("map-options")) {
            CamelContext camelContext = context.getBean(CamelContext.class);
            Map<String, Object> apiProperties = camelContext.getRestConfiguration().getApiProperties();
            assertEquals("From a system property", apiProperties.get("api.title"));
            assertEquals("Only in the configuration file", apiProperties.get("api.description"));
            ThreadPoolProfile profile = camelContext.getExecutorServiceManager().getThreadPoolProfile("file-pool");
            assertNotNull(profile);
            assertEquals(4, profile.getPoolSize());
            assertEquals(6, profile.getMaxPoolSize());
        } finally {
            originals.forEach((name, original) -> {
                if (original != null) {
                    System.setProperty(name, original);
                } else {
                    System.clearProperty(name);
                }
            });
        }
    }

    @Test
    void theMapEntriesOfEnvironmentVariablesAreOnlyLoadedWithAFilter() {
        PropertySource variables = PropertySource.of("custom-env", Map.of("CAMEL_THREADPOOL_CONFIG_ENVPOOL_POOLSIZE", "8"),
            PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE, PropertySource.Origin.of("custom-env"));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(variables).start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            Properties loaded = source.loadProperties(name -> name.startsWith("camel.threadpool."));
            assertEquals(Set.of("camel.threadpool.config[envpool].poolsize"), loaded.stringPropertyNames());
            assertEquals("8", loaded.getProperty("camel.threadpool.config[envpool].poolsize"));
            assertTrue(source.loadProperties().stringPropertyNames().stream().noneMatch(name -> name.startsWith("camel.threadpool.")));
        }
    }

    @Test
    void theParsedNamesAreForgottenWhenThePropertiesAreGone() {
        try (ApplicationContext context = ApplicationContext.builder()
            .propertySources(PropertySource.of("app", Map.of("camel.rest.api-properties.api.title", "Orders"), 0))
            .start()) {
            MicronautPropertiesSource source = new MicronautPropertiesSource(context.getEnvironment());
            source.loadProperties(name -> name.startsWith("camel.rest."));
            assertTrue(source.parsedNames().contains("camel.rest.api-properties.api.title"), source.parsedNames()::toString);

            context.getEnvironment().removePropertySource(context.getEnvironment().getPropertySources().stream()
                .filter(propertySource -> propertySource.getName().equals("app")).findFirst().orElseThrow());
            source.loadProperties(name -> name.startsWith("camel.rest."));
            assertFalse(source.parsedNames().contains("camel.rest.api-properties.api.title"), source.parsedNames()::toString);
        }
    }

    @Test
    void parsesTheNamesOfMapOptions() {
        assertEquals(new MicronautPropertiesSource.MapName("camel.rest.api-properties", false, ".api.title", false),
            MicronautPropertiesSource.parseMapName("camel.rest.apiProperties.api.title"));
        assertEquals(new MicronautPropertiesSource.MapName("camel.cluster.kubernetes.cluster-labels", false, "[app]", true),
            MicronautPropertiesSource.parseMapName("camel.cluster.kubernetes.cluster-labels[app]"));
        assertEquals(new MicronautPropertiesSource.MapName("camel.threadpool.config", true, "", true),
            MicronautPropertiesSource.parseMapName("camel.threadpool.config"));
        assertEquals("", MicronautPropertiesSource.parseMapName("camel.rest.binding-mode").option());
        assertEquals("", MicronautPropertiesSource.parseMapName("camel.rest[x].y").option());
    }

    private static Properties restOptions(MicronautPropertiesSource source) {
        return source.loadProperties(name -> name.startsWith("camel.rest."));
    }

    private static Map<String, Object> ordered(String firstName, String firstValue, String secondName, String secondValue) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(firstName, firstValue);
        properties.put(secondName, secondValue);
        return properties;
    }

    private static Map<String, String> mapOptions(Map<String, Object> low, Map<String, Object> high) {
        try (ApplicationContext context = ApplicationContext.builder()
            .propertySources(PropertySource.of("low", low, 0), PropertySource.of("high", high, 1000))
            .start()) {
            Properties properties = new MicronautPropertiesSource(context.getEnvironment())
                .loadProperties(name -> name.startsWith("camel.rest.") || name.startsWith("camel.threadpool.") || name.startsWith("camel.main.global"));
            return values(properties);
        }
    }

    private static Map<String, String> values(Properties properties) {
        Map<String, String> values = new HashMap<>();
        properties.stringPropertyNames().forEach(name -> values.put(name, properties.getProperty(name)));
        return values;
    }

    @Test
    void everyMapOptionOfCamelMainIsRewritten() throws IOException {
        Set<String> mapOptions = new HashSet<>();
        try (InputStream in = CamelContext.class.getClassLoader().getResourceAsStream("META-INF/camel-main-configuration-metadata.json")) {
            assertNotNull(in, "camel-main metadata");
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            Matcher option = Pattern.compile("\\{ \"name\": \"([^\"]+)\"[^}]*?\"javaType\": \"java\\.util\\.Map[\"<]").matcher(json);
            while (option.find()) {
                mapOptions.add(io.micronaut.core.naming.NameUtils.hyphenate(option.group(1)));
            }
        }
        assertTrue(mapOptions.contains("camel.threadpool.config"), mapOptions::toString);
        Set<String> rewritten = new HashSet<>(CamelMapOptions.VALUES);
        assertEquals(Set.of("camel.threadpool.config"), CamelMapOptions.GROUPS);
        rewritten.addAll(CamelMapOptions.GROUPS);
        assertEquals(mapOptions, rewritten, "map options of camel-main");
    }
}
