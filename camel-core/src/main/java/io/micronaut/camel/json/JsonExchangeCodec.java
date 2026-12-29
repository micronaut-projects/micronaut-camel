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
package io.micronaut.camel.json;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.Endpoint;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePattern;
import org.apache.camel.ExchangePropertyKey;
import org.apache.camel.Message;
import org.apache.camel.support.DefaultExchange;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Writes the message of an exchange as JSON with the Micronaut {@link JsonMapper}, and reads it back,
 * for the repositories that persist exchanges, such as aggregation repositories. It replaces Java
 * serialization, which needs every stored type to be {@link java.io.Serializable} and, in a native image,
 * registered for serialization.
 *
 * <p>The JSON keeps the type name of every value, so that the body and the headers are read back with
 * their types. A value can be:</p>
 * <ul>
 *     <li>a JDK value type: strings, numbers, booleans, characters, {@code byte[]}, {@link UUID},
 *     {@link Date}, {@link Timestamp} and the {@code java.time} types</li>
 *     <li>a type that Micronaut Serialization deserializes, introspected at compile time: a {@code @Serdeable}
 *     ({@code @Serdeable.Deserializable}) type</li>
 *     <li>a type of the {@value #ALLOWED_TYPES} list, such as an {@code @Introspected} type with
 *     micronaut-jackson-databind</li>
 *     <li>a list, set or map with string keys of such values</li>
 * </ul>
 *
 * <p>Other types are never instantiated from the stored type names: the allowed types are indexed once, and an
 * unknown type name fails without being looked up or remembered. The JSON is bounded, when it is written as when it is
 * read, so that an exchange that is stored can be read back: at most {@value #MAX_SIZE} ({@value #DEFAULT_MAX_SIZE}
 * bytes in UTF-8 by default) and values nested at most {@value #MAX_DEPTH}
 * ({@value #DEFAULT_MAX_DEPTH} by default) levels deep.</p>
 *
 * <p>The codec stores the exchange ID, the exchange pattern, the body, the headers, the variables and the
 * aggregation properties, like Camel's own codecs, and the list that the list aggregation strategies of Camel,
 * such as {@code AggregationStrategies.groupedBody()} and {@code groupedExchange()}, keep in the
 * {@code CamelGroupedExchange} property: the grouped bodies, or the grouped exchanges with their ID, pattern,
 * body, headers and variables. It reads back no other property from the stored JSON. Headers and variables
 * whose values cannot be stored are left out, and a body (or grouped body) that cannot be stored fails. Sorted
 * maps and sets keep their order, but are read back as
 * {@link TreeMap} and {@link TreeSet} only when they use the natural order: those with a comparator are read back
 * as {@link LinkedHashMap} and {@link LinkedHashSet}, in the order of the comparator.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Requires(classes = JsonMapper.class)
@Requires(beans = JsonMapper.class)
public class JsonExchangeCodec {

    /**
     * The class names of the types, besides the JDK value types and the {@code @Serdeable} types, whose values
     * are stored and read back.
     */
    public static final String ALLOWED_TYPES = "micronaut.camel.json.exchange-codec.allowed-types";
    /**
     * The maximum size in bytes, in UTF-8, of the JSON of an exchange that is stored or read.
     */
    public static final String MAX_SIZE = "micronaut.camel.json.exchange-codec.max-size";
    /**
     * The maximum depth of the nested values of an exchange.
     */
    public static final String MAX_DEPTH = "micronaut.camel.json.exchange-codec.max-depth";
    /**
     * The default maximum size, 16 MiB.
     */
    public static final long DEFAULT_MAX_SIZE = 16L * 1024 * 1024;
    /**
     * The default maximum depth.
     */
    public static final int DEFAULT_MAX_DEPTH = 32;

    private static final Logger LOG = LoggerFactory.getLogger(JsonExchangeCodec.class);

    private static final String DESERIALIZABLE = "io.micronaut.serde.annotation.Serdeable$Deserializable";

    private static final String EXCHANGE_ID = "exchangeId";
    private static final String PATTERN = "pattern";
    private static final String BODY = "body";
    private static final String HEADERS = "headers";
    private static final String VARIABLES = "variables";
    private static final String PROPERTIES = "properties";
    private static final String FROM_ENDPOINT = "fromEndpoint";
    private static final String TYPE = "type";
    private static final String VALUE = "value";
    private static final String ITEMS = "items";
    private static final String ENTRIES = "entries";
    private static final String EXCHANGE = "exchange";
    private static final String EXCHANGE_TYPE = Exchange.class.getName();
    // the list of the grouped bodies or exchanges of AggregationStrategies.groupedBody() and groupedExchange()
    private static final String GROUPED_EXCHANGE = ExchangePropertyKey.GROUPED_EXCHANGE.getName();

    private static final List<String> AGGREGATION_PROPERTIES = List.of(
        Exchange.AGGREGATED_SIZE,
        Exchange.AGGREGATED_TIMEOUT,
        Exchange.AGGREGATED_COMPLETED_BY,
        Exchange.AGGREGATED_CORRELATION_KEY,
        Exchange.AGGREGATED_COLLECTION_GUARD
    );

    private static final Map<String, Class<?>> VALUE_TYPES = valueTypes(
        String.class, Boolean.class, Character.class, Byte.class, Short.class, Integer.class, Long.class,
        Float.class, Double.class, BigInteger.class, BigDecimal.class, byte[].class, UUID.class, Date.class,
        Timestamp.class, Instant.class, LocalDate.class, LocalTime.class, LocalDateTime.class, OffsetDateTime.class,
        ZonedDateTime.class, Duration.class
    );

    private static final Map<String, Supplier<Collection<Object>>> COLLECTIONS = Map.of(
        ArrayList.class.getName(), ArrayList::new,
        LinkedList.class.getName(), LinkedList::new,
        LinkedHashSet.class.getName(), LinkedHashSet::new,
        TreeSet.class.getName(), TreeSet::new
    );

    private static final Map<String, Supplier<Map<String, Object>>> MAPS = Map.of(
        LinkedHashMap.class.getName(), LinkedHashMap::new,
        TreeMap.class.getName(), TreeMap::new
    );

    private final JsonMapper jsonMapper;
    private final List<Class<?>> allowedTypes;
    private final long maxSize;
    private final int maxDepth;
    // the deserializable types by name, indexed once, when first needed; misses are never remembered
    private final AtomicReference<@Nullable Map<String, Class<?>>> typeIndex = new AtomicReference<>();

    /**
     * A codec of the JDK value types and the {@code @Serdeable} types, with the default limits.
     *
     * @param jsonMapper The JSON mapper
     */
    public JsonExchangeCodec(JsonMapper jsonMapper) {
        this(jsonMapper, List.of(), DEFAULT_MAX_SIZE, DEFAULT_MAX_DEPTH);
    }

    /**
     * @param jsonMapper   The JSON mapper
     * @param allowedTypes The types, besides the JDK value types and the {@code @Serdeable} types, whose values are
     *                     stored and read back
     * @param maxSize      The maximum size in bytes, in UTF-8, of the JSON of an exchange that is stored or read
     * @param maxDepth     The maximum depth of the nested values of an exchange
     */
    public JsonExchangeCodec(JsonMapper jsonMapper, Collection<Class<?>> allowedTypes, long maxSize, int maxDepth) {
        if (maxSize <= 0 || maxDepth <= 0) {
            throw new IllegalArgumentException("The maximum size and depth must be positive");
        }
        this.jsonMapper = jsonMapper;
        this.allowedTypes = List.copyOf(allowedTypes);
        this.maxSize = maxSize;
        this.maxDepth = maxDepth;
    }

    /**
     * The codec bean, configured with the {@value #ALLOWED_TYPES}, {@value #MAX_SIZE} and {@value #MAX_DEPTH}
     * properties.
     *
     * @param jsonMapper   The JSON mapper
     * @param allowedTypes The class names of the other types whose values are stored and read back
     * @param maxSize      The maximum size in bytes, in UTF-8, of the JSON of an exchange that is stored or read
     * @param maxDepth     The maximum depth of the nested values of an exchange
     */
    @Inject
    public JsonExchangeCodec(JsonMapper jsonMapper,
                             @Property(name = ALLOWED_TYPES) @Nullable List<String> allowedTypes,
                             @Property(name = MAX_SIZE) @Nullable Long maxSize,
                             @Property(name = MAX_DEPTH) @Nullable Integer maxDepth) {
        this(jsonMapper, classes(allowedTypes), maxSize != null ? maxSize : DEFAULT_MAX_SIZE,
            maxDepth != null ? maxDepth : DEFAULT_MAX_DEPTH);
    }

    /**
     * Writes an exchange.
     *
     * @param exchange   The exchange
     * @param allHeaders Whether to store the headers and variables of any supported type, or only those of JDK
     *                   value types
     * @return The JSON
     * @throws IOException if the body cannot be stored, or the JSON is larger than the maximum size, so that it could
     * not be read back
     */
    public byte[] encode(Exchange exchange, boolean allHeaders) throws IOException {
        byte[] json = jsonMapper.writeValueAsBytes(Argument.of(JsonNode.class), toTree(exchange, allHeaders));
        checkWrittenSize(json.length);
        return json;
    }

    /**
     * Writes an exchange as a string, for the stores of strings.
     *
     * @param exchange   The exchange
     * @param allHeaders Whether to store the headers and variables of any supported type, or only those of JDK
     *                   value types
     * @return The JSON
     * @throws IOException if the body cannot be stored, or the JSON is larger than the maximum size in UTF-8, so that it
     * could not be read back
     */
    public String encodeToString(Exchange exchange, boolean allHeaders) throws IOException {
        String json = jsonMapper.writeValueAsString(Argument.of(JsonNode.class), toTree(exchange, allHeaders), StandardCharsets.UTF_8);
        checkWrittenSize(utf8Length(json));
        return json;
    }

    /**
     * Writes an exchange.
     *
     * @param exchange   The exchange
     * @param allHeaders Whether to store the headers and variables of any supported type, or only those of JDK
     *                   value types
     * @param out        The stream to write to, which receives nothing when the exchange cannot be stored
     * @throws IOException if the body cannot be stored, or the JSON is larger than the maximum size, so that it could
     * not be read back
     */
    public void encode(Exchange exchange, boolean allHeaders, OutputStream out) throws IOException {
        out.write(encode(exchange, allHeaders));
    }

    /**
     * Reads an exchange written by this codec.
     *
     * @param camelContext The Camel context of the new exchange
     * @param data         The JSON
     * @return The exchange
     * @throws IOException if the JSON cannot be read, is too large or holds types that are not allowed
     */
    public Exchange decode(CamelContext camelContext, byte[] data) throws IOException {
        checkSize(data.length);
        return read(camelContext, () -> jsonMapper.readValue(data, Argument.of(JsonNode.class)));
    }

    /**
     * Reads an exchange written by this codec.
     *
     * @param camelContext The Camel context of the new exchange
     * @param json         The JSON
     * @return The exchange
     * @throws IOException if the JSON cannot be read, is too large or holds types that are not allowed
     */
    public Exchange decode(CamelContext camelContext, String json) throws IOException {
        // the size in UTF-8, as the other overloads read it
        checkSize(utf8Length(json));
        return read(camelContext, () -> jsonMapper.readValue(json, Argument.of(JsonNode.class)));
    }

    /**
     * Reads an exchange written by this codec. The stream is read up to the maximum size.
     *
     * @param camelContext The Camel context of the new exchange
     * @param in           The JSON
     * @return The exchange
     * @throws IOException if the JSON cannot be read, is too large or holds types that are not allowed
     */
    public Exchange decode(CamelContext camelContext, InputStream in) throws IOException {
        return read(camelContext, () -> jsonMapper.readValue(new BoundedInputStream(in, maxSize), Argument.of(JsonNode.class)));
    }

    /**
     * Resolves a type name of the stored JSON to a type that may be read: a JDK value type, a
     * {@code @Serdeable.Deserializable} type or an allowed type. Subclasses may allow more types, but should not
     * instantiate arbitrary types from the stored names, and should not remember the names they do not allow.
     *
     * @param name The type name
     * @return The type, empty if values of the type may not be read
     */
    protected Optional<Class<?>> resolveType(String name) {
        Class<?> type = VALUE_TYPES.get(name);
        if (type == null) {
            type = typeIndex().get(name);
        }
        return Optional.ofNullable(type);
    }

    /**
     * @param type A type
     * @return Whether values of the type may be stored with all the headers or as the body, which are the types
     * that {@link #resolveType(String)} reads back
     */
    protected boolean isSupported(Class<?> type) {
        return resolveType(type.getName()).filter(resolved -> resolved == type).isPresent();
    }

    /**
     * @return The {@code @Serdeable.Deserializable} and allowed types by name, indexed once
     */
    final Map<String, Class<?>> typeIndex() {
        Map<String, Class<?>> index = typeIndex.get();
        if (index == null) {
            synchronized (this) {
                index = typeIndex.get();
                if (index == null) {
                    Map<String, Class<?>> types = new HashMap<>();
                    for (Class<?> type : BeanIntrospector.SHARED.findIntrospectedTypes(
                        reference -> reference.isPresent() && reference.getAnnotationMetadata().hasStereotype(DESERIALIZABLE))) {
                        types.put(type.getName(), type);
                    }
                    for (Class<?> type : allowedTypes) {
                        types.put(type.getName(), type);
                    }
                    index = Map.copyOf(types);
                    typeIndex.set(index);
                }
            }
        }
        return index;
    }

    private JsonNode toTree(Exchange exchange, boolean allHeaders) throws IOException {
        Map<String, JsonNode> root = writeMessage(exchange, allHeaders, 0);
        Map<String, Object> properties = new LinkedHashMap<>();
        for (String property : AGGREGATION_PROPERTIES) {
            Object value = exchange.getProperty(property);
            if (value != null) {
                properties.put(property, value);
            }
        }
        // a correlation key may be of a @Serdeable type
        JsonNode propertiesNode = writeEntries(properties, true, "property", 0);
        Object grouped = exchange.getProperty(GROUPED_EXCHANGE);
        if (grouped != null) {
            Map<String, JsonNode> entries = new LinkedHashMap<>();
            propertiesNode.entries().forEach(entry -> entries.put(entry.getKey(), entry.getValue()));
            entries.put(GROUPED_EXCHANGE, writeGrouped(grouped, allHeaders));
            propertiesNode = JsonNode.createObjectNode(entries);
        }
        if (propertiesNode.size() > 0) {
            root.put(PROPERTIES, propertiesNode);
        }
        Endpoint from = exchange.getFromEndpoint();
        if (from != null) {
            root.put(FROM_ENDPOINT, JsonNode.createStringNode(from.getEndpointUri()));
        }
        return JsonNode.createObjectNode(root);
    }

    /**
     * Writes the exchange ID, the exchange pattern, the body, the headers and the variables of an exchange.
     */
    private Map<String, JsonNode> writeMessage(Exchange exchange, boolean allHeaders, int depth) throws IOException {
        Map<String, JsonNode> root = new LinkedHashMap<>();
        root.put(EXCHANGE_ID, JsonNode.createStringNode(exchange.getExchangeId()));
        root.put(PATTERN, JsonNode.createStringNode(exchange.getPattern().name()));
        Message message = exchange.getMessage();
        Object body = message.getBody();
        JsonNode bodyNode = write(body, true, depth);
        if (bodyNode == null) {
            throw new IOException("The body of type " + body.getClass().getName() + " cannot be stored as JSON: "
                + "use a JDK value type, a collection or a type that Micronaut Serialization deserializes, such as a @Serdeable type");
        }
        root.put(BODY, bodyNode);
        if (message.hasHeaders()) {
            root.put(HEADERS, writeEntries(message.getHeaders(), allHeaders, "header", depth));
        }
        if (exchange.hasVariables()) {
            root.put(VARIABLES, writeEntries(exchange.getVariables(), allHeaders, "variable", depth));
        }
        return root;
    }

    /**
     * Writes the list of the grouped bodies (stored like a body) or exchanges (stored with their ID, pattern,
     * body, headers and variables) of Camel's list aggregation strategies, which fails like a body that cannot be
     * stored.
     */
    private JsonNode writeGrouped(Object grouped, boolean allHeaders) throws IOException {
        if (!(grouped instanceof List<?> list)) {
            throw new IOException("The grouped exchanges of type " + grouped.getClass().getName() + " cannot be stored as JSON");
        }
        List<JsonNode> items = new ArrayList<>(list.size());
        for (Object item : list) {
            JsonNode node;
            if (item instanceof Exchange exchange) {
                // the exchange is a value of the list, one level above its body, headers and variables
                checkWrittenDepth(1);
                node = JsonNode.createObjectNode(Map.of(TYPE, JsonNode.createStringNode(EXCHANGE_TYPE),
                    EXCHANGE, JsonNode.createObjectNode(writeMessage(exchange, allHeaders, 2))));
            } else {
                node = write(item, true, 1);
                if (node == null) {
                    throw new IOException("The grouped body of type " + item.getClass().getName() + " cannot be stored as JSON: "
                        + "use a JDK value type, a collection or a type that Micronaut Serialization deserializes, such as a @Serdeable type");
                }
            }
            items.add(node);
        }
        return JsonNode.createObjectNode(Map.of(TYPE, JsonNode.createStringNode(ArrayList.class.getName()), ITEMS, JsonNode.createArrayNode(items)));
    }

    private JsonNode writeEntries(Map<String, Object> values, boolean allTypes, String kind, int depth) {
        Map<String, JsonNode> entries = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            JsonNode node;
            try {
                node = write(entry.getValue(), allTypes, depth);
            } catch (IOException | RuntimeException e) {
                node = null;
            }
            if (node != null) {
                entries.put(entry.getKey(), node);
            } else if (LOG.isDebugEnabled()) {
                LOG.debug("Not storing the {} {} of type {}", kind, entry.getKey(), entry.getValue().getClass().getName());
            }
        }
        return JsonNode.createObjectNode(entries);
    }

    @SuppressWarnings("unchecked")
    private @Nullable JsonNode write(@Nullable Object value, boolean allTypes, int depth) throws IOException {
        if (value == null) {
            return JsonNode.nullNode();
        }
        checkWrittenDepth(depth);
        if (value instanceof Map<?, ?> map) {
            return writeMap(map, allTypes, depth);
        }
        if (value instanceof Collection<?> collection) {
            return writeCollection(collection, allTypes, depth);
        }
        Class<Object> type = (Class<Object>) value.getClass();
        // the exact classes: a subclass is stored with its own name, so only if it is a type that is read back
        if (value.getClass() == BigDecimal.class || value.getClass() == BigInteger.class) {
            // as a string, which keeps the scale
            return JsonNode.createObjectNode(Map.of(TYPE, JsonNode.createStringNode(type.getName()), VALUE, JsonNode.createStringNode(value.toString())));
        }
        if (value.getClass() == Timestamp.class) {
            // as an instant, which keeps the nanoseconds
            return JsonNode.createObjectNode(Map.of(TYPE, JsonNode.createStringNode(type.getName()), VALUE, JsonNode.createStringNode(((Timestamp) value).toInstant().toString())));
        }
        if (VALUE_TYPES.containsKey(type.getName()) || (allTypes && isSupported(type))) {
            JsonNode node = jsonMapper.writeValueToTree(Argument.of(type), value);
            return JsonNode.createObjectNode(Map.of(TYPE, JsonNode.createStringNode(type.getName()), VALUE, node));
        }
        return null;
    }

    private @Nullable JsonNode writeMap(Map<?, ?> map, boolean allTypes, int depth) throws IOException {
        Map<String, JsonNode> entries = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            JsonNode node = entry.getKey() instanceof String ? write(entry.getValue(), allTypes, depth + 1) : null;
            if (node == null) {
                return null;
            }
            entries.put((String) entry.getKey(), node);
        }
        // a map sorted by a comparator, which is not stored, keeps its order as a linked map
        String type = map instanceof SortedMap<?, ?> sorted && sorted.comparator() == null ? TreeMap.class.getName() : LinkedHashMap.class.getName();
        return JsonNode.createObjectNode(Map.of(TYPE, JsonNode.createStringNode(type), ENTRIES, JsonNode.createObjectNode(entries)));
    }

    private @Nullable JsonNode writeCollection(Collection<?> collection, boolean allTypes, int depth) throws IOException {
        List<JsonNode> items = new ArrayList<>(collection.size());
        for (Object item : collection) {
            JsonNode node = write(item, allTypes, depth + 1);
            if (node == null) {
                return null;
            }
            items.add(node);
        }
        return JsonNode.createObjectNode(Map.of(TYPE, JsonNode.createStringNode(collectionType(collection)), ITEMS, JsonNode.createArrayNode(items)));
    }

    private static String collectionType(Collection<?> collection) {
        if (collection instanceof SortedSet<?> sorted) {
            // a set sorted by a comparator, which is not stored, keeps its order as a linked set
            return sorted.comparator() == null ? TreeSet.class.getName() : LinkedHashSet.class.getName();
        } else if (collection instanceof Set<?>) {
            return LinkedHashSet.class.getName();
        } else if (collection instanceof LinkedList<?>) {
            return LinkedList.class.getName();
        }
        return ArrayList.class.getName();
    }

    private Exchange fromTree(CamelContext camelContext, JsonNode root) throws IOException {
        if (!root.isObject()) {
            throw new IOException("Not an exchange written by " + JsonExchangeCodec.class.getSimpleName());
        }
        Exchange exchange = readMessage(camelContext, root, 0);
        JsonNode properties = root.get(PROPERTIES);
        if (properties != null) {
            for (Map.Entry<String, JsonNode> entry : properties.entries()) {
                // only the properties that the codec writes: never the other properties of Camel
                if (AGGREGATION_PROPERTIES.contains(entry.getKey()) || GROUPED_EXCHANGE.equals(entry.getKey())) {
                    exchange.setProperty(entry.getKey(), read(camelContext, entry.getValue(), 0));
                }
            }
        }
        JsonNode from = root.get(FROM_ENDPOINT);
        if (from != null && from.isString()) {
            Endpoint endpoint = camelContext.hasEndpoint(from.getStringValue());
            if (endpoint != null) {
                exchange.getExchangeExtension().setFromEndpoint(endpoint);
            }
        }
        return exchange;
    }

    /**
     * Reads the exchange ID, the exchange pattern, the body, the headers and the variables of an exchange.
     */
    private Exchange readMessage(CamelContext camelContext, JsonNode root, int depth) throws IOException {
        Exchange exchange = new DefaultExchange(camelContext);
        JsonNode exchangeId = root.get(EXCHANGE_ID);
        if (exchangeId != null && exchangeId.isString()) {
            exchange.setExchangeId(exchangeId.getStringValue());
        }
        JsonNode pattern = root.get(PATTERN);
        if (pattern != null && pattern.isString()) {
            exchange.setPattern(pattern(pattern.getStringValue()));
        }
        Message message = exchange.getMessage();
        message.setBody(read(camelContext, root.get(BODY), depth));
        JsonNode headers = root.get(HEADERS);
        if (headers != null) {
            for (Map.Entry<String, JsonNode> entry : headers.entries()) {
                message.setHeader(entry.getKey(), read(camelContext, entry.getValue(), depth));
            }
        }
        JsonNode variables = root.get(VARIABLES);
        if (variables != null) {
            for (Map.Entry<String, JsonNode> entry : variables.entries()) {
                exchange.setVariable(entry.getKey(), read(camelContext, entry.getValue(), depth));
            }
        }
        return exchange;
    }

    private static ExchangePattern pattern(String name) throws IOException {
        for (ExchangePattern pattern : ExchangePattern.values()) {
            if (pattern.name().equals(name)) {
                return pattern;
            }
        }
        throw new IOException("Unknown exchange pattern: " + name);
    }

    private @Nullable Object read(CamelContext camelContext, @Nullable JsonNode node, int depth) throws IOException {
        if (node == null || node.isNull()) {
            return null;
        }
        if (depth >= maxDepth) {
            throw new IOException("The stored values are nested more than " + maxDepth + " levels deep");
        }
        JsonNode typeNode = node.get(TYPE);
        if (typeNode == null || !typeNode.isString()) {
            throw new IOException("A stored value has no type");
        }
        String typeName = typeNode.getStringValue();
        JsonNode exchange = node.get(EXCHANGE);
        if (exchange != null && EXCHANGE_TYPE.equals(typeName) && exchange.isObject()) {
            return readMessage(camelContext, exchange, depth + 1);
        }
        JsonNode items = node.get(ITEMS);
        if (items != null) {
            return readCollection(camelContext, typeName, items, depth);
        }
        JsonNode entries = node.get(ENTRIES);
        if (entries != null) {
            return readMap(camelContext, typeName, entries, depth);
        }
        Class<?> type = resolveType(typeName)
            .orElseThrow(() -> new IOException("The stored type " + typeName + " is not allowed: only JDK value types, "
                + "types that Micronaut Serialization deserializes and the types of " + ALLOWED_TYPES + " are read"));
        return readValue(node.get(VALUE), type);
    }

    private Collection<Object> readCollection(CamelContext camelContext, String typeName, JsonNode items, int depth) throws IOException {
        Supplier<Collection<Object>> factory = COLLECTIONS.get(typeName);
        if (factory == null) {
            throw new IOException("Unsupported collection type: " + typeName);
        }
        Collection<Object> collection = factory.get();
        for (JsonNode item : items.values()) {
            collection.add(read(camelContext, item, depth + 1));
        }
        return collection;
    }

    private Map<String, Object> readMap(CamelContext camelContext, String typeName, JsonNode entries, int depth) throws IOException {
        Supplier<Map<String, Object>> factory = MAPS.get(typeName);
        if (factory == null) {
            throw new IOException("Unsupported map type: " + typeName);
        }
        Map<String, Object> map = factory.get();
        for (Map.Entry<String, JsonNode> entry : entries.entries()) {
            map.put(entry.getKey(), read(camelContext, entry.getValue(), depth + 1));
        }
        return map;
    }

    private @Nullable Object readValue(@Nullable JsonNode value, Class<?> type) throws IOException {
        if (value == null || value.isNull()) {
            return null;
        } else if (type == BigDecimal.class && value.isString()) {
            return new BigDecimal(value.getStringValue());
        } else if (type == BigInteger.class && value.isString()) {
            return new BigInteger(value.getStringValue());
        } else if (type == Timestamp.class && value.isString()) {
            try {
                return Timestamp.from(Instant.parse(value.getStringValue()));
            } catch (DateTimeParseException e) {
                throw new IOException("Invalid timestamp: " + value.getStringValue(), e);
            }
        }
        return jsonMapper.readValueFromTree(value, Argument.of(type));
    }

    private Exchange read(CamelContext camelContext, JsonReader reader) throws IOException {
        try {
            return fromTree(camelContext, reader.read());
        } catch (RuntimeException e) {
            // the JSON mappers may throw unchecked exceptions, such as those of Jackson 3, which wrap the I/O exceptions
            throw new IOException("Cannot read the stored exchange: " + e.getMessage(), e);
        }
    }

    private void checkWrittenDepth(int depth) throws IOException {
        if (depth >= maxDepth) {
            throw new IOException("The values are nested more than " + maxDepth + " levels deep");
        }
    }

    private void checkWrittenSize(long size) throws IOException {
        if (size > maxSize) {
            throw new IOException("The exchange of " + size + " bytes is larger than " + maxSize + " bytes (" + MAX_SIZE
                + "): it is not stored, as it could not be read back");
        }
    }

    /**
     * @return The length in UTF-8 of a string, counted up to just above the maximum size
     */
    private long utf8Length(String json) {
        long length = 0;
        for (int i = 0; i < json.length() && length <= maxSize; i++) {
            char c = json.charAt(i);
            if (c < 0x80) {
                length++;
            } else if (c < 0x800) {
                length += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < json.length() && Character.isLowSurrogate(json.charAt(i + 1))) {
                length += 4;
                i++;
            } else {
                length += 3;
            }
        }
        return length;
    }

    private void checkSize(long size) throws IOException {
        if (size > maxSize) {
            throw new IOException("The stored exchange of " + size + " bytes is larger than " + maxSize + " bytes (" + MAX_SIZE + ")");
        }
    }

    private static List<Class<?>> classes(@Nullable List<String> names) {
        if (names == null) {
            return List.of();
        }
        List<Class<?>> classes = new ArrayList<>(names.size());
        for (String name : names) {
            String trimmed = name.trim();
            if (!trimmed.isEmpty()) {
                classes.add(ClassUtils.forName(trimmed, JsonExchangeCodec.class.getClassLoader())
                    .orElseThrow(() -> new ConfigurationException("The class " + trimmed + " of " + ALLOWED_TYPES + " is not on the classpath")));
            }
        }
        return classes;
    }

    private static Map<String, Class<?>> valueTypes(Class<?>... types) {
        Map<String, Class<?>> map = new HashMap<>();
        for (Class<?> type : types) {
            map.put(type.getName(), type);
        }
        return Map.copyOf(map);
    }

    /**
     * Reads the JSON tree.
     */
    @FunctionalInterface
    private interface JsonReader {
        JsonNode read() throws IOException;
    }

    /**
     * A stream that fails once more than a maximum number of bytes are read.
     */
    private static final class BoundedInputStream extends FilterInputStream {

        private final long maxSize;
        private long count;

        BoundedInputStream(InputStream in, long maxSize) {
            super(in);
            this.maxSize = maxSize;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                count(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int read = super.read(b, off, len);
            if (read > 0) {
                count(read);
            }
            return read;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            count(skipped);
            return skipped;
        }

        @Override
        public boolean markSupported() {
            return false;
        }

        private void count(long read) throws IOException {
            count += read;
            if (count > maxSize) {
                throw new IOException("The stored exchange is larger than " + maxSize + " bytes (" + MAX_SIZE + ")");
            }
        }
    }
}
