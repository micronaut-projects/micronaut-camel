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

import io.micronaut.camel.annotation.CamelConfig;
import io.micronaut.context.env.Environment;
import io.micronaut.context.env.EnvironmentPropertySource;
import io.micronaut.context.env.KubernetesEnvironmentPropertySource;
import io.micronaut.context.env.PropertyEntry;
import io.micronaut.context.env.PropertyPlaceholderResolver;
import io.micronaut.context.env.PropertySource;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.IntSummaryStatistics;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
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
// generates CamelMapOptions, the camel-main options that are maps
@CamelConfig(mapOptions = true)
public final class MicronautPropertiesSource implements LoadablePropertiesSource, LocationPropertiesSource, Ordered {

    /**
     * The location reported to Camel for properties that come from Micronaut.
     */
    public static final String LOCATION = "micronaut";

    private static final PropertiesLocation PROPERTIES_LOCATION = new PropertiesLocation(LOCATION);
    private static final String CAMEL_PREFIX = "camel.";
    /**
     * The map options, each with whether its entries are groups of options.
     */
    private static final Map<String, Boolean> MAP_OPTIONS = mapOptions();
    private static final int MIN_OPTION_SEGMENTS = optionSegments(true);
    private static final int MAX_OPTION_SEGMENTS = optionSegments(false);
    /**
     * The parse result of a {@code camel.*} name that belongs to no map option.
     */
    private static final MapName NOT_A_MAP_NAME = new MapName("", false, "", false);
    private static final String RANDOM_PREFIX = "random.";
    private static final String CAMEL_VARIABLE_PREFIX = "CAMEL_";
    private static final List<String> CAMEL_PLUGGABLE_PREFIXES = List.of("CAMEL_COMPONENT_", "CAMEL_DATAFORMAT_", "CAMEL_LANGUAGE_");
    /**
     * The indexed names of a property that is not a list. It is shared, so that the names of the
     * properties that are not lists, such as those of environment variables, allocate nothing.
     */
    private static final List<String> NOT_INDEXED = List.of();

    private final Environment environment;
    private final Map<String, List<String>> variableNames = new ConcurrentHashMap<>();
    private final Map<String, MapName> mapNames = new ConcurrentHashMap<>();
    private final Map<String, RandomValue> randomValues = new ConcurrentHashMap<>();
    // the property sources in the order in which Micronaut applied them at the last load, and the entries that Micronaut
    // had then for a property of each, by their names. Guarded by this
    private List<PropertySource> applied = List.of();
    private final Map<String, PropertyEntry> samples = new HashMap<>();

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
        Set<String> camelNames = new HashSet<>();
        // in a bulk listing, the names of the properties that may hold credentials
        @Nullable Set<String> withheld = includeVariables ? null : new HashSet<>();
        for (Map.Entry<String, List<String>> entry : propertyNames(includeVariables, withheld).entrySet()) {
            // test the name first: reading a value resolves its placeholders, which may not resolve
            String name = entry.getKey();
            MapName mapName = mapName(name, camelNames);
            // the entries of a map option are read below, with the keys of the map as written; an option set as
            // a whole, such as to the reference of a bean, is a property as any other
            boolean property = mapName == null || mapName.isOption() && entry.getValue().isEmpty();
            if (property && !isWithheld(withheld, name)) {
                load(answer, filter, name, entry.getValue());
            }
        }
        // Micronaut flattens maps to dotted keys, while camel-main binds map entries with the
        // option[key] syntax: read each entry of a map option with its key as written
        MapEntries mapEntries = mapEntries(includeVariables, camelNames);
        mapEntries.entries().forEach((camelKey, entry) -> {
            if ((includeVariables || !mayHoldCredentials(camelKey, entry)) && filter.test(camelKey)) {
                Object value = mapEntryValue(entry, mapEntries.winners());
                if (value != null && !(value instanceof Map<?, ?>)) {
                    answer.put(LOCATION, camelKey, asString(value));
                }
            }
        });
        // forget the names that a refreshed environment no longer has
        mapNames.keySet().retainAll(camelNames);
        randomValues.keySet().retainAll(camelNames);
        return answer;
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
     * Whether an entry of a map option may hold credentials, so a bulk listing leaves it out as it
     * leaves out the other properties: its key is sensitive, or its raw value may hold credentials in one of the
     * property sources that set it.
     *
     * @param camelKey The name of the entry in Camel's {@code option[key]} syntax
     * @param entry The entry
     * @return True if the entry may hold credentials
     */
    private static boolean mayHoldCredentials(String camelKey, MapEntry entry) {
        return SensitiveUtils.containsSensitive(camelKey.replace('[', '.').replace("]", ""))
            || entry.credentials();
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
     * The value of an entry of a map option: the one Micronaut has for the property, with its placeholders resolved.
     * It stays the same when it is read again, a random value included, and is that of a property source added
     * while the application runs, which overrides the others whatever its order.
     *
     * <p>Micronaut has one value for the names that only differ by their kebab case or camel case form: that of the
     * one it applied last. When it is not the one of the entry, as one property source has several of them, or as they
     * are different keys of the map, the value is the one that the name has as written.</p>
     *
     * @param entry The entry
     * @param winners The name of the property whose value Micronaut has, by the names it gives to the properties
     * @return The value, or {@code null}
     */
    private @Nullable Object mapEntryValue(MapEntry entry, Map<String, String> winners) {
        if (entry.value() == null) {
            return environment.getProperty(entry.name(), Object.class).orElse(null);
        }
        if (entry.name().equals(winners.get(entry.environmentName()))) {
            Object value = environment.getProperty(entry.environmentName(), Object.class).orElse(null);
            if (value != null) {
                return value;
            }
        }
        Object value = environment.getPropertyEntry(entry.name())
            .filter(property -> property.raw().equals(entry.name()))
            .map(PropertyEntry::value)
            .orElse(entry.value());
        return value instanceof CharSequence text ? resolve(entry.name(), text.toString()) : value;
    }

    /**
     * Resolves the placeholders of a value, the random ones once: as in Micronaut, they keep their value until the text
     * changes, and the others are resolved each time.
     */
    private String resolve(String name, String text) {
        // concurrent loads get the same value, and each load draws the values that were not needed until then
        RandomValue random = randomValues.compute(name, (key, known) ->
            new RandomValue(text, drawRandomValues(known != null && known.text().equals(text) ? known.value() : text)));
        return environment.getPlaceholderResolver().resolveRequiredPlaceholders(random.value());
    }

    /**
     * @param text A text with placeholders
     * @return The text with the values of the random expressions in place of them
     */
    private String drawRandomValues(String text) {
        StringBuilder answer = new StringBuilder();
        int from = 0;
        int start = text.indexOf("${");
        int end = text.indexOf('}', start);
        while (start >= 0 && end >= 0) {
            answer.append(text, from, start).append(drawRandomValue(text.substring(start + 2, end)));
            from = end + 1;
            start = text.indexOf("${", from);
            end = text.indexOf('}', start);
        }
        return answer.append(text, from, text.length()).toString();
    }

    /**
     * Draws the value of a placeholder that has a random expression, such as {@code ${random.uuid}} or
     * {@code ${app.id:random.uuid:none}}. As in Micronaut, the last part is a default value when there are several, so
     * that of {@code ${app.id:random.uuid}} is the text {@code random.uuid}, and there is one expression before a
     * default value in backticks.
     *
     * @param placeholder What is between the braces
     * @return The value, the placeholder with the value as its default one if other expressions come first, or the same
     * placeholder if it has no random expression or if one before it has a value, so that the random one is not needed
     */
    private String drawRandomValue(String placeholder) {
        PropertyPlaceholderResolver resolver = environment.getPlaceholderResolver();
        int quoted = placeholder.indexOf(":`");
        List<String> parts = quoted < 0 ? List.of(placeholder.trim().split(":", -1)) : List.of(placeholder.substring(0, quoted).trim(), "");
        List<String> expressions = parts.subList(0, Math.max(1, parts.size() - 1));
        String random = expressions.stream()
            .filter(expression -> expression.regionMatches(true, 0, RANDOM_PREFIX, 0, RANDOM_PREFIX.length()))
            .findFirst().orElse(null);
        // the expressions before the random one are resolved each time
        List<String> before = random == null ? List.of() : expressions.subList(0, expressions.indexOf(random));
        if (random == null || before.stream().anyMatch(expression -> resolver.resolvePlaceholders("${" + expression + '}').isPresent())) {
            return "${" + placeholder + '}';
        }
        String value = resolver.resolveRequiredPlaceholders("${" + random + '}');
        return before.isEmpty() ? value : "${" + String.join(":", before) + ':' + value + '}';
    }

    /**
     * The entries of the map options, by their names in Camel's {@code option[key]} syntax, each with the
     * property that sets it.
     *
     * <p>An entry can be set in several forms: {@code option.key} or {@code option[key]}, with the option in
     * kebab case or in camel case. The property sources are read in the order in which Micronaut applies
     * them, so the entry takes the property of the property source that wins in Micronaut, whatever its
     * form. Within one property source, Camel's {@code option[key]} syntax wins over the dotted form, and
     * kebab case over camel case.</p>
     *
     * @param includeVariables Whether to include the environment variables
     * @param camelNames The {@code camel.*} property names seen, to which the names read are added
     * @return The entries
     */
    private MapEntries mapEntries(boolean includeVariables, Set<String> camelNames) {
        MapEntries entries = new MapEntries(new LinkedHashMap<>(), new HashMap<>());
        for (PropertySource propertySource : appliedSources()) {
            Map<String, MapEntry> sourceEntries = new HashMap<>();
            if (propertySource.getConvention() != PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE) {
                for (String name : propertySource) {
                    addMapEntries(sourceEntries, camelNames, name, null, propertySource.get(name), entries.winners()::put);
                }
            } else if (includeVariables) {
                addVariableMapEntries(sourceEntries, camelNames, propertySource);
            }
            sourceEntries.forEach((camelKey, entry) -> entries.entries().merge(camelKey, entry, MapEntry::overriddenBy));
        }
        return entries;
    }

    /**
     * The property sources in the order in which Micronaut has applied them: by their order when the environment starts
     * or is refreshed, and then those added while the application runs, whatever their order, as they were added. A
     * property source added between a refresh and the next load counts as one of the refresh. One that replaces another
     * of the same name counts as added, but before those with new names that were added since the last load too: it
     * takes the place of the other in Micronaut, which does not tell when.
     *
     * @return The property sources, the one that wins last
     */
    private synchronized List<PropertySource> appliedSources() {
        Collection<PropertySource> registered = environment.getPropertySources();
        List<PropertySource> sources = new ArrayList<>(registered);
        if (samples.entrySet().stream().anyMatch(sample -> propertyEntry(sample.getKey()) == sample.getValue())) {
            // not refreshed since the last load: Micronaut creates the entries of all the properties again when it is
            Set<PropertySource> added = Collections.newSetFromMap(new IdentityHashMap<>());
            added.addAll(registered);
            sources = new ArrayList<>(applied);
            // what stays is what is still registered, followed by what was not there yet
            sources.removeIf(source -> !added.remove(source));
            registered.stream().filter(added::contains).forEach(sources::add);
        } else {
            sources.sort(Comparator.comparingInt(PropertySource::getOrder));
        }
        applied = List.copyOf(sources);
        samples.clear();
        for (PropertySource source : sources) {
            Iterator<String> names = source.iterator();
            PropertyEntry entry = names.hasNext() ? propertyEntry(names.next()) : null;
            if (entry != null) {
                samples.put(entry.property(), entry);
            }
        }
        return sources;
    }

    private @Nullable PropertyEntry propertyEntry(String name) {
        return environment.getPropertyEntry(name).orElse(null);
    }

    private void addVariableMapEntries(Map<String, MapEntry> entries, Set<String> camelNames, PropertySource propertySource) {
        boolean processEnvironment = isProcessEnvironment(propertySource);
        for (String variable : propertySource) {
            // camel-main reads the CAMEL_* variables of the process environment itself
            if (!processEnvironment || !isCamelVariable(variable)) {
                for (String name : variableNames.computeIfAbsent(variable, MicronautPropertiesSource::environmentVariableNames)) {
                    addMapEntry(entries, camelNames, name, name, null);
                }
            }
        }
    }

    /**
     * Adds the map entries that a property sets.
     *
     * @param entries The entries, by their names in Camel's syntax
     * @param camelNames The {@code camel.*} property names seen, to which the names read are added
     * @param name The name of the property
     * @param environmentName The name Micronaut gives to a property of a nested map, or {@code null}
     * @param value The value
     * @param added Called with the name in Micronaut and the name as written of each entry added
     */
    private void addMapEntries(Map<String, MapEntry> entries, Set<String> camelNames, String name, @Nullable String environmentName,
                               @Nullable Object value, BiConsumer<String, String> added) {
        // only the properties under camel.* can be map entries
        if (!name.regionMatches(true, 0, CAMEL_PREFIX, 0, Math.min(name.length(), CAMEL_PREFIX.length()))) {
            return;
        }
        String known = environmentName != null ? environmentName : NameUtils.hyphenate(name, true);
        if (value instanceof Map<?, ?> map) {
            // a nested map holds properties of its own, whose names Micronaut keeps as written
            map.forEach((key, nested) -> addMapEntries(entries, camelNames, name + '.' + key, known + '.' + key, nested, added));
        } else {
            if (addMapEntry(entries, camelNames, name, known, value)) {
                added.accept(known, name);
            }
        }
    }

    private boolean addMapEntry(Map<String, MapEntry> entries, Set<String> camelNames, String name, String environmentName,
                                @Nullable Object value) {
        MapName mapName = mapName(name, camelNames);
        String camelKey = mapName != null ? mapName.camelKey() : null;
        if (mapName == null || camelKey == null) {
            return false;
        }
        MapEntry entry = new MapEntry(name, environmentName, value, mapName.rank(), mayHoldCredentials(value));
        entries.merge(camelKey, entry, (current, other) ->
            other.winsOver(current) ? current.overriddenBy(other) : other.overriddenBy(current));
        return true;
    }

    /**
     * The map option a property name belongs to, if any. The names that do not start with {@code camel.}
     * are skipped without allocating, and the others are parsed once: the result only depends on the
     * name, so it stays right when the environment is refreshed.
     *
     * @param name The property name
     * @param camelNames The {@code camel.*} property names seen, to which the name is added
     * @return The map option of the name, or {@code null}
     */
    private @Nullable MapName mapName(String name, Set<String> camelNames) {
        if (!name.regionMatches(true, 0, CAMEL_PREFIX, 0, CAMEL_PREFIX.length())) {
            return null;
        }
        camelNames.add(name);
        MapName mapName = mapNames.computeIfAbsent(name, MicronautPropertiesSource::parseMapName);
        return mapName == NOT_A_MAP_NAME ? null : mapName;
    }

    /**
     * Parses a property name that may belong to a map option: the option is the first segments of the
     * name, in kebab case or in camel case, up to a dot or to Camel's {@code [key]} syntax.
     *
     * @param name The property name
     * @return The map option of the name, or {@link #NOT_A_MAP_NAME}
     */
    static MapName parseMapName(String name) {
        int end = segmentEnd(name, 0);
        for (int segments = 1; segments <= MAX_OPTION_SEGMENTS; segments++) {
            if (segments >= MIN_OPTION_SEGMENTS) {
                String prefix = name.substring(0, end);
                String option = NameUtils.hyphenate(prefix, true);
                Boolean groups = MAP_OPTIONS.get(option);
                if (groups != null) {
                    return new MapName(option, groups, name.substring(end), option.equals(prefix));
                }
            }
            if (end == name.length() || name.charAt(end) == '[') {
                break;
            }
            end = segmentEnd(name, end + 1);
        }
        return NOT_A_MAP_NAME;
    }

    /**
     * @param name The property name
     * @param start The start of a segment
     * @return The end of the segment: a dot, a bracket or the end of the name
     */
    private static int segmentEnd(String name, int start) {
        int end = start;
        while (end < name.length() && name.charAt(end) != '.' && name.charAt(end) != '[') {
            end++;
        }
        return end;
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

    /**
     * @return The property names whose map option is cached
     */
    Set<String> parsedNames() {
        return Set.copyOf(mapNames.keySet());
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

    private static Map<String, Boolean> mapOptions() {
        Map<String, Boolean> options = new HashMap<>();
        CamelMapOptions.VALUES.forEach(option -> options.put(option, false));
        CamelMapOptions.GROUPS.forEach(option -> options.put(option, true));
        return Map.copyOf(options);
    }

    private static int optionSegments(boolean min) {
        IntSummaryStatistics segments = MAP_OPTIONS.keySet().stream()
            .mapToInt(option -> option.split("\\.").length)
            .summaryStatistics();
        return min ? segments.getMin() : segments.getMax();
    }

    /**
     * A property name of a map option.
     *
     * @param option The map option, in kebab case
     * @param groups Whether the entries of the option are groups of options, such as the thread pool profiles
     * @param rest The rest of the name, as written, which holds the key: {@code .key} or {@code [key]}
     * @param canonical Whether the option is written in kebab case
     */
    record MapName(String option, boolean groups, String rest, boolean canonical) {

        /**
         * @return Whether the name is that of the option, rather than of one of its entries
         */
        boolean isOption() {
            return rest.isEmpty();
        }

        /**
         * The name of the entry in Camel's syntax: {@code option[key]}, or {@code option[name].setting}, with the
         * setting in kebab case, for the options whose entries are groups of options. The key is kept as written,
         * dots included.
         *
         * @return The name of the entry, or {@code null} when the property sets no entry
         */
        @Nullable String camelKey() {
            String key;
            String after;
            if (rest.startsWith("[")) {
                int close = groups ? rest.indexOf(']') : rest.lastIndexOf(']');
                if (close < 0) {
                    return null;
                }
                key = rest.substring(1, close);
                after = rest.substring(close + 1);
            } else if (rest.startsWith(".")) {
                int dot = groups ? rest.indexOf('.', 1) : -1;
                key = dot < 0 ? rest.substring(1) : rest.substring(1, dot);
                after = dot < 0 ? "" : rest.substring(dot);
            } else {
                // the option itself, which is not a map
                return null;
            }
            return key.isEmpty() ? null : camelKey(key, after);
        }

        private @Nullable String camelKey(String key, String after) {
            if (after.isEmpty()) {
                return option + '[' + key + ']';
            }
            if (!groups || after.length() < 2 || after.charAt(0) != '.') {
                return null;
            }
            // the settings of a group are options, which Camel binds in any case: kebab case keeps one name per setting
            return option + '[' + key + "]." + NameUtils.hyphenate(after.substring(1), true);
        }

        /**
         * @return The rank of the form of the name, within one property source: Camel's {@code [key]} syntax
         * wins over the dotted form, and kebab case over camel case, for the option first and then for the setting
         * of a group
         */
        int rank() {
            String camelKey = camelKey();
            int setting = groups && camelKey != null ? camelKey.indexOf("].") : -1;
            boolean canonicalSetting = setting < 0 || camelKey == null || rest.endsWith(camelKey.substring(setting + 1));
            return (rest.startsWith("[") ? 4 : 0) + (canonical ? 2 : 0) + (canonicalSetting ? 1 : 0);
        }
    }

    /**
     * The property that sets an entry of a map option.
     *
     * @param name The property name
     * @param environmentName The name Micronaut gives to the property
     * @param value The value in its property source, or {@code null} for the names of environment variables
     * @param rank The rank of the form of the name
     * @param credentials Whether a property that sets the entry, in this property source or in another, may hold credentials
     */
    private record MapEntry(String name, String environmentName, @Nullable Object value, int rank, boolean credentials) {

        /**
         * @return Whether this property wins over another one of the same property source, whatever their order
         */
        boolean winsOver(MapEntry other) {
            return rank == other.rank ? name.compareTo(other.name) < 0 : rank > other.rank;
        }

        /**
         * @return The other property, which may hold credentials if this one may
         */
        MapEntry overriddenBy(MapEntry other) {
            return credentials && !other.credentials ? new MapEntry(other.name, other.environmentName, other.value, other.rank, true) : other;
        }
    }

    /**
     * The entries of the map options.
     *
     * @param entries The entries, by their names in Camel's {@code option[key]} syntax
     * @param winners The name of the property that Micronaut applied last, by the name it gives to it and to the
     *                properties whose name only differs by its kebab case or camel case form, those of other entries
     *                included
     */
    private record MapEntries(Map<String, MapEntry> entries, Map<String, String> winners) {
    }

    /**
     * A value with random placeholders.
     *
     * @param text The text with the placeholders
     * @param value The text with the values of the random placeholders that were needed so far
     */
    private record RandomValue(String text, String value) {
    }

    /**
     * Reads camel-main's names of the components, data formats and languages once, when a
     * {@code CAMEL_*} variable first needs them.
     */
    private static final class CamelMain {
        static final MainHelper HELPER = new MainHelper();
    }
}
