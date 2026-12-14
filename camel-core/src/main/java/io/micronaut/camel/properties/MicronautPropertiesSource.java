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

import io.micronaut.context.env.Environment;
import io.micronaut.context.env.PropertySource;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import org.apache.camel.Ordered;
import org.apache.camel.component.properties.LocationPropertiesSource;
import org.apache.camel.component.properties.PropertiesLocation;
import org.apache.camel.main.MainHelper;
import org.apache.camel.spi.LoadablePropertiesSource;
import org.apache.camel.util.OrderedLocationProperties;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * A Camel {@link LoadablePropertiesSource} backed by the Micronaut {@link Environment}.
 *
 * <p>Camel resolves {@code {{name}}} placeholders through it, and camel-main reads every
 * {@code camel.*} option from it, so {@code camel.main.*}, {@code camel.component.*} and the other
 * Camel configuration groups can be set in any Micronaut property source. Loading the properties in
 * bulk returns the properties of the whole environment that the filter Camel passes accepts.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class MicronautPropertiesSource implements LoadablePropertiesSource, LocationPropertiesSource, Ordered {

    /**
     * The location reported to Camel for properties that come from Micronaut.
     */
    public static final String LOCATION = "micronaut";

    private static final PropertiesLocation PROPERTIES_LOCATION = new PropertiesLocation(LOCATION);
    private static final String CAMEL_VARIABLE_PREFIX = "CAMEL_";
    private static final List<String> CAMEL_PLUGGABLE_PREFIXES = List.of("CAMEL_COMPONENT_", "CAMEL_DATAFORMAT_", "CAMEL_LANGUAGE_");

    private final Environment environment;
    private volatile Map<PropertySource, List<String>> environmentVariableNames = Map.of();

    /**
     * @param environment The environment
     */
    public MicronautPropertiesSource(Environment environment) {
        this.environment = environment;
    }

    @Override
    public String getName() {
        return "MicronautPropertiesSource";
    }

    @Override
    public PropertiesLocation getLocation() {
        return PROPERTIES_LOCATION;
    }

    @Override
    public @Nullable String getProperty(String name) {
        String value = lookup(name);
        if (value == null) {
            String hyphenated = NameUtils.hyphenate(name);
            if (!hyphenated.equals(name)) {
                value = lookup(hyphenated);
            }
        }
        return value;
    }

    @Override
    public Properties loadProperties() {
        return loadProperties(name -> true);
    }

    @Override
    public Properties loadProperties(Predicate<String> filter) {
        OrderedLocationProperties answer = new OrderedLocationProperties();
        for (String name : propertyNames()) {
            // test the name first: reading a value resolves its placeholders, which may not resolve
            if (filter.test(name)) {
                environment.getProperty(name, Object.class)
                    .filter(value -> !(value instanceof Map<?, ?>))
                    .ifPresent(value -> answer.put(LOCATION, name, asString(value)));
            }
        }
        return answer;
    }

    @Override
    public void reloadProperties(String location) {
        // Micronaut owns the property sources; a refresh of the environment is visible on the next lookup
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST;
    }

    private @Nullable String lookup(String name) {
        return environment.getProperty(name, Object.class).map(MicronautPropertiesSource::asString).orElse(null);
    }

    /**
     * The names of the properties in the environment's property sources. The values are read from
     * the environment, so the property source that wins in Micronaut wins here too.
     *
     * @return The property names
     */
    private Set<String> propertyNames() {
        Map<PropertySource, List<String>> previous = environmentVariableNames;
        Map<PropertySource, List<String>> current = new IdentityHashMap<>();
        Set<String> names = new LinkedHashSet<>();
        for (PropertySource propertySource : environment.getPropertySources()) {
            if (propertySource.getConvention() == PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE) {
                List<String> derived = previous.get(propertySource);
                if (derived == null) {
                    derived = environmentVariableNames(propertySource);
                }
                current.put(propertySource, derived);
                names.addAll(derived);
            } else {
                for (String name : propertySource) {
                    addNames(names, name, propertySource.get(name));
                }
            }
        }
        // keep the names of the sources still in the environment, so a source added later is read
        environmentVariableNames = current;
        return names;
    }

    /**
     * The property names that come from a source of environment variables.
     *
     * <p>A {@code CAMEL_*} variable gets the name camel-main gives it, as only camel-main knows which
     * underscores separate the words of an option name. A variable of the process environment is
     * left out, as camel-main reads those itself. Any other variable gives the names Micronaut
     * derives from it.</p>
     *
     * @param propertySource The property source
     * @return The property names
     */
    private static List<String> environmentVariableNames(PropertySource propertySource) {
        List<String> names = new ArrayList<>();
        Map<String, String> camelVariables = new LinkedHashMap<>();
        for (String variable : propertySource) {
            String upperCase = variable.toUpperCase(Locale.US);
            if (!upperCase.startsWith(CAMEL_VARIABLE_PREFIX)) {
                addEnvironmentVariableNames(names, variable);
            } else if (System.getenv(variable) == null && !isKubernetesServiceVariable(upperCase)) {
                camelVariables.put(upperCase, variable);
            }
        }
        if (!camelVariables.isEmpty()) {
            names.addAll(camelMainNames(camelVariables));
        }
        return names;
    }

    /**
     * The names camel-main gives the {@code CAMEL_*} environment variables: a component, data format
     * or language option is matched against the names camel-main knows, and any other variable is
     * put in lower case with each underscore replaced by a dot.
     *
     * @param variables The variables, by their upper case name
     * @return The property names
     */
    private static Set<String> camelMainNames(Map<String, String> variables) {
        Map<String, String> pluggable = new LinkedHashMap<>();
        Set<String> names = new LinkedHashSet<>();
        variables.forEach((upperCase, variable) -> {
            if (CAMEL_PLUGGABLE_PREFIXES.stream().anyMatch(upperCase::startsWith)) {
                pluggable.put(upperCase, variable);
            } else {
                names.add(upperCase.toLowerCase(Locale.US).replace('_', '.'));
            }
        });
        if (!pluggable.isEmpty()) {
            Properties translated = new Properties();
            MainHelper helper = new MainHelper();
            // the known names first, then the rest as options of custom components, data formats and languages
            for (boolean custom : new boolean[] {false, true}) {
                helper.addComponentEnvVariables(pluggable, translated, custom);
                helper.addDataFormatEnvVariables(pluggable, translated, custom);
                helper.addLanguageEnvVariables(pluggable, translated, custom);
            }
            names.addAll(translated.stringPropertyNames());
        }
        return names;
    }

    private static boolean isKubernetesServiceVariable(String upperCase) {
        // camel-main skips these too
        return upperCase.endsWith("_SERVICE_HOST") || upperCase.endsWith("_SERVICE_PORT")
            || upperCase.endsWith("_PORT") || upperCase.contains("_PORT_");
    }

    private static void addNames(Set<String> names, String name, @Nullable Object value) {
        if (value instanceof Map<?, ?> map) {
            // a nested map holds properties of its own
            map.forEach((key, nested) -> addNames(names, name + '.' + key, nested));
        } else {
            names.add(listName(name));
        }
    }

    /**
     * The name of the list an indexed property belongs to, so {@code names[0]} gives {@code names},
     * whose value Micronaut resolves as the list and Camel reads as comma-separated values, the form
     * camel-main's options take. A name that goes on after the index, such as {@code people[0].name},
     * is kept as it is.
     *
     * @param name The property name
     * @return The name to load
     */
    static String listName(String name) {
        int bracket = name.indexOf('[');
        if (bracket <= 0) {
            return name;
        }
        int index = bracket;
        while (index < name.length() && name.charAt(index) == '[') {
            int close = name.indexOf(']', index);
            if (close <= index + 1 || !isDigits(name, index + 1, close)) {
                return name;
            }
            index = close + 1;
        }
        return index == name.length() ? name.substring(0, bracket) : name;
    }

    private static boolean isDigits(String text, int start, int end) {
        for (int i = start; i < end; i++) {
            if (!Character.isDigit(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Adds the property names Micronaut derives from an environment variable: the variable in lower
     * case with each underscore replaced by a dot or a hyphen, so {@code GREETING_PREFIX} gives
     * {@code greeting.prefix} and {@code greeting-prefix}.
     *
     * @param names    The names to add to
     * @param variable The name of the environment variable
     */
    private static void addEnvironmentVariableNames(List<String> names, String variable) {
        String name = variable.toLowerCase(Locale.ENGLISH);
        List<String> derived = List.of("");
        int start = 0;
        int separator;
        while ((separator = name.indexOf('_', start)) > -1) {
            derived = append(derived, name.substring(start, separator), true);
            start = separator + 1;
        }
        names.addAll(append(derived, name.substring(start), false));
    }

    private static List<String> append(List<String> prefixes, String word, boolean separated) {
        List<String> result = new ArrayList<>(prefixes.size() * 2);
        for (String prefix : prefixes) {
            if (separated) {
                result.add(prefix + word + '.');
                result.add(prefix + word + '-');
            } else {
                result.add(prefix + word);
            }
        }
        return result;
    }

    private static String asString(Object value) {
        if (value instanceof Collection<?> collection) {
            return collection.stream().map(String::valueOf).collect(Collectors.joining(","));
        }
        return value.toString();
    }
}
