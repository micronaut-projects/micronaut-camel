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
import io.micronaut.context.env.EnvironmentPropertySource;
import io.micronaut.context.env.KubernetesEnvironmentPropertySource;
import io.micronaut.context.env.PropertySource;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.naming.conventions.StringConvention;
import org.apache.camel.Ordered;
import org.apache.camel.component.properties.LocationPropertiesSource;
import org.apache.camel.component.properties.PropertiesLocation;
import org.apache.camel.main.MainHelper;
import org.apache.camel.spi.LoadablePropertiesSource;
import org.apache.camel.util.OrderedLocationProperties;
import org.apache.camel.util.SensitiveUtils;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * A Camel {@link LoadablePropertiesSource} backed by the Micronaut {@link Environment}.
 *
 * <p>Camel resolves {@code {{name}}} placeholders through it, and camel-main reads every
 * {@code camel.*} option from it, so {@code camel.main.*}, {@code camel.component.*} and the other
 * Camel configuration groups can be set in any Micronaut property source. Loading the properties in
 * bulk with a filter returns the properties of the whole environment that the filter Camel passes
 * accepts. Loading them without a filter, which only lists them, as Camel's developer console does,
 * leaves out the properties that come from environment variables, which often hold credentials, as
 * Camel's own properties component does.</p>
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

    /**
     * The camel-main options of type {@code Map<String, String>}. The whole key under one of these
     * options, which may contain dots, is the map key.
     */
    static final Set<String> VALUE_MAP_OPTIONS = Set.of(
        "camel.main.global-options",
        "camel.cluster.infinispan.configuration-properties",
        "camel.cluster.kubernetes.cluster-labels",
        "camel.rest.api-properties",
        "camel.rest.component-properties",
        "camel.rest.consumer-properties",
        "camel.rest.cors-headers",
        "camel.rest.data-format-properties",
        "camel.rest.endpoint-properties",
        "camel.rest.validation-levels"
    );

    /**
     * The camel-main options that map a name to a group of options, such as the thread pool profiles
     * of {@code camel.threadpool.config.<id>.*}: the first segment after the option is the map key.
     */
    static final Set<String> OBJECT_MAP_OPTIONS = Set.of("camel.threadpool.config");

    private static final PropertiesLocation PROPERTIES_LOCATION = new PropertiesLocation(LOCATION);
    private static final String CAMEL_VARIABLE_PREFIX = "CAMEL_";
    private static final List<String> CAMEL_PLUGGABLE_PREFIXES = List.of("CAMEL_COMPONENT_", "CAMEL_DATAFORMAT_", "CAMEL_LANGUAGE_");
    /**
     * The indexed names of a property that is not a list. It is shared, so that the names of the
     * properties that are not lists, such as those of environment variables, allocate nothing.
     */
    private static final List<String> NOT_INDEXED = List.of();

    private final Environment environment;
    private final Map<String, List<String>> variableNames = new ConcurrentHashMap<>();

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

    /**
     * {@inheritDoc}
     *
     * <p>As the values are listed in bulk, such as by Camel's developer console, the properties that
     * may hold credentials are left out:</p>
     * <ul>
     *     <li>those that only come from environment variables, as the process environment often
     *     holds credentials;</li>
     *     <li>those whose name Camel considers sensitive, such as a password or a token, or whose
     *     value holds a map with such a key, in a list or not;</li>
     *     <li>those whose value has a placeholder, in a list or a map or not, as resolving it may
     *     read any other property, an environment variable included.</li>
     * </ul>
     * <p>They are still resolved by name, and loaded with a filter.</p>
     *
     * @return The properties that may be listed
     */
    @Override
    public Properties loadProperties() {
        return load(name -> true, false);
    }

    @Override
    public Properties loadProperties(Predicate<String> filter) {
        return load(filter, true);
    }

    private Properties load(Predicate<String> filter, boolean includeVariables) {
        OrderedLocationProperties answer = new OrderedLocationProperties();
        // in a bulk listing, the names of the properties that may hold credentials
        @Nullable Set<String> withheld = includeVariables ? null : new HashSet<>();
        for (Map.Entry<String, List<String>> entry : propertyNames(includeVariables, withheld).entrySet()) {
            // test the name first: reading a value resolves its placeholders, which may not resolve
            String name = entry.getKey();
            // a map option is read below, with the keys of the map as written
            if (mapOption(name) == null && !isWithheld(withheld, name)) {
                load(answer, filter, name, entry.getValue());
            }
        }
        loadMapOptions(answer, filter, withheld);
        return answer;
    }

    /**
     * Loads the entries of the map options.
     *
     * @param answer The properties loaded
     * @param filter The filter
     * @param withheld The names of the properties whose value may hold credentials, in a bulk listing
     */
    private void loadMapOptions(OrderedLocationProperties answer, Predicate<String> filter, @Nullable Set<String> withheld) {
        // in a bulk listing, the entries of the map options are left out as the other properties are
        Predicate<String> entryFilter = withheld == null ? filter : filter.and(key -> !SensitiveUtils.containsSensitive(key.replace('[', '.').replace("]", "")));
        // Micronaut flattens maps to dotted keys, while camel-main binds map entries with the
        // option[key] syntax: read each map option as a map with its keys as written
        for (String option : VALUE_MAP_OPTIONS) {
            if (withheld == null || !withholds(withheld, option)) {
                entries(option).forEach((key, value) -> putMapEntry(answer, entryFilter, option + '[' + key + ']', value));
            }
        }
        for (String option : OBJECT_MAP_OPTIONS) {
            if (withheld != null && withholds(withheld, option)) {
                continue;
            }
            entries(option).forEach((key, value) -> {
                if (value instanceof Map<?, ?> group) {
                    // option[name].setting, read by Micronaut as a map of maps
                    group.forEach((setting, settingValue) ->
                        putMapEntry(answer, entryFilter, option + '[' + key + "]." + setting, settingValue));
                } else {
                    int dot = key.indexOf('.');
                    String camelKey = dot < 0 ? option + '[' + key + ']' : option + '[' + key.substring(0, dot) + ']' + key.substring(dot);
                    putMapEntry(answer, entryFilter, camelKey, value);
                }
            });
        }
    }

    /**
     * Whether a bulk listing leaves a property out, as it may hold credentials.
     *
     * @param withheld The names of the properties whose value may hold credentials, in a bulk listing
     * @param name The property name
     * @return True if the property is left out
     */
    private static boolean isWithheld(@Nullable Set<String> withheld, String name) {
        return withheld != null && (withheld.contains(name) || SensitiveUtils.containsSensitive(name));
    }

    /**
     * Loads a property, or the indexed names of the list it is that the filter asks for.
     *
     * @param answer The properties loaded
     * @param filter The filter
     * @param name The property name
     * @param indexedNames The indexed names of the list the property is, if any
     */
    private void load(OrderedLocationProperties answer, Predicate<String> filter, String name, List<String> indexedNames) {
        if (filter.test(name)) {
            load(answer, name);
            return;
        }
        // an indexed name, when the filter asks for it but not for the list it belongs to
        for (String indexed : indexedNames) {
            if (filter.test(indexed)) {
                load(answer, indexed);
            }
        }
    }

    /**
     * Whether a bulk listing leaves out a map option, as a property under it may hold credentials.
     *
     * @param withheld The names of the properties that may hold credentials
     * @param option The map option, in kebab case
     * @return True if a property under the option, written in kebab or camel case, is withheld
     */
    private static boolean withholds(Set<String> withheld, String option) {
        String camelCase = Arrays.stream(option.split("\\."))
            .map(segment -> NameUtils.camelCase(segment, true))
            .collect(Collectors.joining("."));
        return withheld.stream().anyMatch(name -> isUnder(name, option) || isUnder(name, camelCase));
    }

    private static boolean isUnder(String name, String option) {
        return name.length() > option.length()
            && name.startsWith(option)
            && (name.charAt(option.length()) == '.' || name.charAt(option.length()) == '[');
    }

    /**
     * The entries of a map option, with their keys as written, whether the option is written in kebab
     * case or in camel case.
     */
    private Map<String, Object> entries(String option) {
        Map<String, Object> entries = new LinkedHashMap<>();
        // Camel's option[key] syntax, which Micronaut reads as a map under the option, with its keys as written
        int dot = option.lastIndexOf('.');
        String leaf = option.substring(dot + 1);
        environment.getProperties(option.substring(0, dot), StringConvention.RAW).forEach((key, value) -> {
            if (value instanceof Map<?, ?> map && leaf.equals(NameUtils.hyphenate(key, true))) {
                map.forEach((name, entry) -> entries.put(String.valueOf(name), entry));
            }
        });
        environment.getProperties(option, StringConvention.RAW).forEach(entries::putIfAbsent);
        String camelCase = Arrays.stream(option.split("\\."))
            .map(segment -> NameUtils.camelCase(segment, true))
            .collect(Collectors.joining("."));
        if (!camelCase.equals(option)) {
            environment.getProperties(camelCase, StringConvention.RAW).forEach(entries::putIfAbsent);
        }
        return entries;
    }

    private static void putMapEntry(OrderedLocationProperties answer, Predicate<String> filter, String key, @Nullable Object value) {
        if (value != null && filter.test(key)) {
            answer.put(LOCATION, key, asString(value));
        }
    }

    /**
     * The map option a key belongs to, if any.
     */
    private static @Nullable String mapOption(String key) {
        String normalized = NameUtils.hyphenate(key, true);
        for (Set<String> options : List.of(VALUE_MAP_OPTIONS, OBJECT_MAP_OPTIONS)) {
            for (String option : options) {
                if (normalized.equals(option) || normalized.startsWith(option + '.') || normalized.startsWith(option + '[')) {
                    return option;
                }
            }
        }
        return null;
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

    private void load(OrderedLocationProperties answer, String name) {
        environment.getProperty(name, Object.class)
            .filter(value -> !(value instanceof Map<?, ?>))
            .ifPresent(value -> answer.put(LOCATION, name, asString(value)));
    }

    /**
     * The names of the properties in the environment's property sources, each with the indexed
     * names of the list it is, if any. The values are read from the environment, so the property
     * source that wins in Micronaut wins here too.
     *
     * @param includeVariables Whether to include the names of environment variables
     * @param withheld If not null, the set to which the names of the properties whose value may hold
     * credentials are added
     * @return The property names
     */
    private Map<String, List<String>> propertyNames(boolean includeVariables, @Nullable Set<String> withheld) {
        Map<String, List<String>> names = new LinkedHashMap<>();
        Set<String> variables = new HashSet<>();
        for (PropertySource propertySource : environment.getPropertySources()) {
            if (propertySource.getConvention() != PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE) {
                for (String name : propertySource) {
                    addNames(names, withheld, name, propertySource.get(name));
                }
            } else if (includeVariables) {
                addVariableNames(names, variables, propertySource);
            }
        }
        if (includeVariables) {
            // forget the variables a refreshed property source no longer has
            variableNames.keySet().retainAll(variables);
        }
        return names;
    }

    /**
     * Adds the property names of the variables of an environment-variable property source.
     *
     * @param names The property names
     * @param variables The variables seen, to which the variables of the source are added
     * @param propertySource The environment-variable property source
     */
    private void addVariableNames(Map<String, List<String>> names, Set<String> variables, PropertySource propertySource) {
        boolean processEnvironment = isProcessEnvironment(propertySource);
        for (String variable : propertySource) {
            // camel-main reads the CAMEL_* variables of the process environment itself
            if (!processEnvironment || !isCamelVariable(variable)) {
                variables.add(variable);
                for (String name : variableNames.computeIfAbsent(variable, MicronautPropertiesSource::environmentVariableNames)) {
                    // the name of a variable is never indexed: no list is allocated for it
                    names.putIfAbsent(name, NOT_INDEXED);
                }
            }
        }
    }

    /**
     * @return The environment variables whose property names are cached
     */
    Set<String> cachedVariables() {
        return Set.copyOf(variableNames.keySet());
    }

    private static boolean isCamelVariable(String variable) {
        return variable.regionMatches(true, 0, CAMEL_VARIABLE_PREFIX, 0, CAMEL_VARIABLE_PREFIX.length());
    }

    private static boolean isProcessEnvironment(PropertySource propertySource) {
        return propertySource instanceof EnvironmentPropertySource
            || propertySource instanceof KubernetesEnvironmentPropertySource;
    }

    /**
     * The property names an environment variable gives. A {@code CAMEL_*} variable gets the name
     * camel-main gives it, as only camel-main knows which underscores separate the words of an
     * option name. Any other variable gives the names Micronaut derives from it.
     *
     * @param variable The name of the environment variable
     * @return The property names
     */
    private static List<String> environmentVariableNames(String variable) {
        if (isCamelVariable(variable)) {
            return List.copyOf(camelMainNames(variable.toUpperCase(Locale.US)));
        }
        String name = variable.toLowerCase(Locale.ENGLISH);
        List<String> derived = List.of("");
        int start = 0;
        int separator;
        while ((separator = name.indexOf('_', start)) > -1) {
            derived = append(derived, name.substring(start, separator), true);
            start = separator + 1;
        }
        return append(derived, name.substring(start), false);
    }

    /**
     * The names camel-main gives a {@code CAMEL_*} environment variable: a component, data format
     * or language option is matched against the names camel-main knows, and any other variable is
     * put in lower case with each underscore replaced by a dot.
     *
     * <p>camel-main also skips the variables that look like Kubernetes service variables, such as
     * those ending in {@code _PORT}. Only the process environment holds those, and its
     * {@code CAMEL_*} variables are left to camel-main, so this does not skip them.</p>
     *
     * @param variable The name of the variable, in upper case
     * @return The property names
     */
    private static Set<String> camelMainNames(String variable) {
        if (CAMEL_PLUGGABLE_PREFIXES.stream().noneMatch(variable::startsWith)) {
            return Set.of(variable.toLowerCase(Locale.US).replace('_', '.'));
        }
        Map<String, String> variables = new HashMap<>(Map.of(variable, variable));
        Properties translated = new Properties();
        MainHelper helper = CamelMain.HELPER;
        // the known names first, then the name of an option of a custom component, data format or language
        for (boolean custom : new boolean[] {false, true}) {
            helper.addComponentEnvVariables(variables, translated, custom);
            helper.addDataFormatEnvVariables(variables, translated, custom);
            helper.addLanguageEnvVariables(variables, translated, custom);
        }
        return translated.stringPropertyNames();
    }

    private static void addNames(Map<String, List<String>> names, @Nullable Set<String> withheld, String name, @Nullable Object value) {
        if (value instanceof Map<?, ?> map) {
            // a nested map holds properties of its own
            map.forEach((key, nested) -> addNames(names, withheld, name + '.' + key, nested));
            return;
        }
        String list = listName(name);
        if (withheld != null && mayHoldCredentials(value)) {
            withheld.add(list);
        }
        if (list.equals(name)) {
            names.putIfAbsent(name, NOT_INDEXED);
            return;
        }
        List<String> indexed = names.get(list);
        if (indexed == null || indexed == NOT_INDEXED) {
            indexed = new ArrayList<>();
            names.put(list, indexed);
        }
        indexed.add(name);
    }

    /**
     * Whether a raw value may hold credentials when it is listed: it has a placeholder, which
     * Micronaut resolves when the value is read, or a nested map with a key Camel considers
     * sensitive, at any depth of the lists and maps it holds.
     *
     * @param value The raw value of a property source
     * @return True if the value may hold credentials
     */
    private static boolean mayHoldCredentials(@Nullable Object value) {
        if (value instanceof CharSequence text) {
            return text.toString().contains("${");
        }
        if (value instanceof Map<?, ?> map) {
            return map.entrySet().stream().anyMatch(entry ->
                SensitiveUtils.containsSensitive(String.valueOf(entry.getKey())) || mayHoldCredentials(entry.getValue()));
        }
        if (value instanceof Iterable<?> elements) {
            for (Object element : elements) {
                if (mayHoldCredentials(element)) {
                    return true;
                }
            }
            return false;
        }
        return value instanceof Object[] elements && Arrays.stream(elements).anyMatch(MicronautPropertiesSource::mayHoldCredentials);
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

    /**
     * Reads camel-main's names of the components, data formats and languages once, when a
     * {@code CAMEL_*} variable first needs them.
     */
    private static final class CamelMain {
        static final MainHelper HELPER = new MainHelper();
    }
}
