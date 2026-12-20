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
import org.apache.camel.spi.ThreadPoolProfile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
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
        systemProperties.forEach(System::setProperty);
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
            systemProperties.keySet().forEach(System::clearProperty);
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

    private static Map<String, String> mapOptions(Map<String, Object> low, Map<String, Object> high) {
        try (ApplicationContext context = ApplicationContext.builder()
            .propertySources(PropertySource.of("low", low, 0), PropertySource.of("high", high, 1000))
            .start()) {
            Properties properties = new MicronautPropertiesSource(context.getEnvironment())
                .loadProperties(name -> name.startsWith("camel.rest.") || name.startsWith("camel.threadpool.") || name.startsWith("camel.main.global"));
            Map<String, String> loaded = new HashMap<>();
            properties.stringPropertyNames().forEach(name -> loaded.put(name, properties.getProperty(name)));
            return loaded;
        }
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
        Set<String> rewritten = new HashSet<>(MicronautPropertiesSource.VALUE_MAP_OPTIONS);
        rewritten.addAll(MicronautPropertiesSource.OBJECT_MAP_OPTIONS);
        assertEquals(mapOptions, rewritten, "map options of camel-main");
    }
}
