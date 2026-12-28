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
package io.micronaut.camel.jsonschema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.core.util.Yaml;
import jakarta.inject.Singleton;
import org.apache.camel.AsyncCallback;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.Message;
import org.apache.camel.Processor;
import org.apache.camel.openapi.OpenApiRestApiProcessorFactory;
import org.apache.camel.spi.RestApiProcessorFactory;
import org.apache.camel.spi.RestConfiguration;
import org.apache.camel.support.processor.DelegateSyncProcessor;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The API documents of the REST DSL, as camel-openapi-java renders them, with the JSON schemas that Micronaut
 * JSON Schema generated at build time for the {@code @JsonSchema} types of {@code type(...)} and
 * {@code outType(...)} in place of the schemas that camel-openapi-java resolves by reflection: the schemas of
 * {@code components.schemas} whose class is such a type are replaced, converted to the schema dialect of the
 * OpenAPI version of the document. Their references to the schemas of other {@code @JsonSchema} types point to
 * the components of those, which are added when camel-openapi-java did not write them, and the subschemas of
 * their {@code $defs} become components too. An application that has a {@code RestApiProcessorFactory} bean of
 * its own keeps it.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Internal
@Requires(beans = JsonSchemaTypes.class)
@Requires(classes = OpenApiRestApiProcessorFactory.class)
// Camel uses a factory of the registry only when there is one
@Requires(missingBeans = RestApiProcessorFactory.class)
@Requires(property = JsonSchemaRestApiProcessorFactory.ENABLED, notEquals = StringUtils.FALSE)
final class JsonSchemaRestApiProcessorFactory implements RestApiProcessorFactory {

    /**
     * Whether the API documents use the generated JSON schemas.
     */
    static final String ENABLED = "micronaut.camel.json-schema.openapi.enabled";
    private static final Logger LOG = LoggerFactory.getLogger(JsonSchemaRestApiProcessorFactory.class);
    private static final String CLASS_NAME_EXTENSION = "x-className";
    private static final String COMPONENTS_PREFIX = "#/components/schemas/";
    private static final String REF = "$ref";
    private static final String DEFS = "$defs";
    private static final String TYPE = "type";
    private static final Pattern NOT_ASCII = Pattern.compile("[^\\x00-\\x7F]+");

    private final JsonSchemaTypes types;
    private final Environment environment;
    private final RestApiProcessorFactory openApi = new OpenApiRestApiProcessorFactory();
    private final Supplier<Generated> schemas = SupplierUtil.memoized(this::readSchemas);

    /**
     * @param types       The {@code @JsonSchema} types
     * @param environment The environment, to read the schemas from
     */
    JsonSchemaRestApiProcessorFactory(JsonSchemaTypes types, Environment environment) {
        this.types = types;
        this.environment = environment;
    }

    @Override
    public Processor createApiProcessor(CamelContext camelContext, String contextPath, RestConfiguration configuration,
                                        Map<String, Object> parameters) throws Exception {
        return new SchemaProcessor(openApi.createApiProcessor(camelContext, contextPath, configuration, parameters));
    }

    private void replaceSchemas(Message message) {
        byte[] body = message.getBody(byte[].class);
        if (body == null || body.length == 0) {
            return;
        }
        byte[] replaced;
        try {
            replaced = replaceSchemas(body, message.getHeader(Exchange.CONTENT_TYPE, String.class), schemas());
        } catch (IOException | RuntimeException e) {
            // the document of Camel rather than none
            LOG.warn("Failed to replace the schemas of the API document with the generated JSON schemas: {}", e.getMessage(), e);
            return;
        }
        if (replaced != body) {
            message.setBody(replaced);
            message.setHeader(Exchange.CONTENT_LENGTH, Integer.toString(replaced.length));
        }
    }

    /**
     * Replaces the schemas of the {@code @JsonSchema} types in an API document.
     *
     * @param body        The document
     * @param contentType Its content type, YAML or else JSON
     * @param generated   The generated schemas
     * @return The document with the generated schemas, or the given document when it has none of their types
     * @throws IOException When the document cannot be parsed
     */
    byte[] replaceSchemas(byte[] body, @Nullable String contentType, Generated generated) throws IOException {
        if (generated.byClass().isEmpty()) {
            return body;
        }
        ObjectMapper mapper = isYaml(body, contentType) ? Yaml.mapper() : Json.mapper();
        if (!(mapper.readTree(body) instanceof ObjectNode document)
            || !(document.at("/components/schemas") instanceof ObjectNode components)) {
            return body;
        }
        boolean openApi30 = document.path("openapi").asText("").startsWith("3.0");
        if (!new Replacement(generated, components, openApi30).replace()) {
            return body;
        }
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(document);
    }

    private static boolean isYaml(byte[] body, @Nullable String contentType) {
        if (contentType != null) {
            return contentType.toLowerCase(Locale.ENGLISH).contains("yaml");
        }
        for (byte b : body) {
            if (!Character.isWhitespace(b)) {
                return b != '{';
            }
        }
        return false;
    }

    private static String className(String name, JsonNode component) {
        JsonNode extension = component.path(CLASS_NAME_EXTENSION).path("format");
        return extension.isTextual() ? extension.asText() : name;
    }

    /**
     * Converts an exclusive bound to OpenAPI 3.0, where it is a flag of the inclusive one. The stricter of the two
     * bounds applies when a schema has both.
     *
     * @param schema    The schema
     * @param exclusive The keyword of the exclusive bound
     * @param inclusive The keyword of the inclusive bound
     * @param minimum   Whether the bounds are minima
     */
    private static void exclusiveBound(ObjectNode schema, String exclusive, String inclusive, boolean minimum) {
        JsonNode bound = schema.get(exclusive);
        if (bound == null || !bound.isNumber()) {
            return;
        }
        JsonNode other = schema.get(inclusive);
        if (other != null && other.isNumber()) {
            int comparison = bound.decimalValue().compareTo(other.decimalValue());
            if (minimum ? comparison < 0 : comparison > 0) {
                schema.remove(exclusive);
                return;
            }
        }
        schema.set(inclusive, bound);
        schema.put(exclusive, true);
    }

    /**
     * Converts the types of a schema to OpenAPI 3.0, which has a single type: {@code null} becomes
     * {@code nullable}, which only applies to the type next to it, and several other types an {@code anyOf} of
     * the types.
     */
    private static void singleType(ObjectNode schema) {
        JsonNode type = schema.get(TYPE);
        if (type == null) {
            return;
        }
        Set<String> names = new LinkedHashSet<>();
        if (type.isArray()) {
            type.forEach(name -> names.add(name.asText()));
        } else {
            names.add(type.asText());
        }
        boolean nullable = names.remove("null");
        if (names.size() == 1) {
            schema.put(TYPE, names.iterator().next());
            if (nullable) {
                schema.put("nullable", true);
            }
            return;
        }
        schema.remove(TYPE);
        if (!names.isEmpty()) {
            ArrayNode anyOf = schema.arrayNode();
            names.forEach(name -> anyOf.addObject().put(TYPE, name));
            if (nullable) {
                ((ObjectNode) anyOf.get(0)).put("nullable", true);
            }
            restrict(schema, "anyOf", anyOf);
        } else if (nullable) {
            // null only, for which there is no type
            restrict(schema, "enum", schema.arrayNode().addNull());
        }
    }

    /**
     * Adds a keyword to a schema, or to its {@code allOf} when it has that keyword already: both apply.
     */
    private static void restrict(ObjectNode schema, String keyword, JsonNode value) {
        if (schema.has(keyword)) {
            ArrayNode allOf = schema.get("allOf") instanceof ArrayNode existing ? existing : schema.putArray("allOf");
            allOf.addObject().set(keyword, value);
        } else {
            schema.set(keyword, value);
        }
    }

    private static String pointerSegment(String segment) {
        return segment.replace("~1", "/").replace("~0", "~");
    }

    /**
     * @param fragment The fragment of a URI reference
     * @return The fragment without percent-encoding, as a JSON pointer is read
     */
    private static String decodeFragment(String fragment) {
        try {
            // a plus sign is not a space in a fragment
            return URLDecoder.decode(fragment.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // not percent-encoded
            return fragment;
        }
    }

    private static String encodeFragment(String fragment) {
        try {
            // URI only encodes the ASCII characters that are not allowed, and its toASCIIString normalizes the others
            return fragment.isEmpty() ? "" : NOT_ASCII.matcher(new URI(null, null, fragment).getRawFragment())
                .replaceAll(characters -> URLEncoder.encode(characters.group(), StandardCharsets.UTF_8));
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Not a fragment: " + fragment, e);
        }
    }

    private static String componentKey(String name) {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    Generated schemas() {
        return schemas.get();
    }

    private Generated readSchemas() {
        List<Schema> all = new ArrayList<>();
        for (JsonSchemaTypes.JsonSchemaType type : types.types()) {
            try (InputStream in = environment.getResourceAsStream(type.resource()).orElse(null)) {
                if (in != null && Json.mapper().readTree(in) instanceof ObjectNode schema) {
                    all.add(new Schema(type.type(), schema.path("$id").asText(null), schema));
                }
            } catch (IOException e) {
                LOG.warn("Failed to read the JSON schema {} of {}: {}", type.resource(), type.type().getName(), e.getMessage());
            }
        }
        return Generated.of(all);
    }

    /**
     * The processor of the API documents: the processor of camel-openapi-java, then the replacement of the
     * schemas, whether the processor is called synchronously or asynchronously.
     */
    private final class SchemaProcessor extends DelegateSyncProcessor {

        SchemaProcessor(Processor processor) {
            super(processor);
        }

        @Override
        public void process(Exchange exchange) throws Exception {
            processor.process(exchange);
            if (exchange.getException() == null) {
                replaceSchemas(exchange.getMessage());
            }
        }

        @Override
        public boolean process(Exchange exchange, AsyncCallback callback) {
            try {
                process(exchange);
            } catch (Exception e) {
                exchange.setException(e);
            }
            callback.done(true);
            return true;
        }
    }

    /**
     * The replacement of the schemas of one document.
     */
    private final class Replacement {

        private final Generated generated;
        private final ObjectNode components;
        private final boolean openApi30;
        // the components of the types, named by camel-openapi-java after the simple or qualified name of the class
        private final Map<String, String> componentsByClass = new LinkedHashMap<>();
        // the components of the subschemas of $defs
        private final Map<Definition, String> definitions = new HashMap<>();
        private final Deque<String> pending = new ArrayDeque<>();

        Replacement(Generated generated, ObjectNode components, boolean openApi30) {
            this.generated = generated;
            this.components = components;
            this.openApi30 = openApi30;
        }

        boolean replace() {
            components.properties().forEach(component -> types.find(className(component.getKey(), component.getValue()))
                .filter(type -> generated.byClass().containsKey(type.type().getName()))
                .ifPresent(type -> componentsByClass.putIfAbsent(type.type().getName(), component.getKey())));
            pending.addAll(componentsByClass.keySet());
            boolean replaced = false;
            while (!pending.isEmpty()) {
                String className = pending.poll();
                Schema schema = generated.byClass().get(className);
                String name = componentsByClass.get(className);
                if (schema == null || name == null) {
                    continue;
                }
                ObjectNode replacement = schema.schema().deepCopy();
                replacement.remove("$schema");
                replacement.remove("$id");
                Map<String, JsonNode> defs = new LinkedHashMap<>();
                hoistDefinitions(replacement, name, defs);
                Context context = new Context(name, schema.id());
                convert(replacement, context);
                JsonNode extension = components.path(name).get(CLASS_NAME_EXTENSION);
                if (extension != null) {
                    replacement.set(CLASS_NAME_EXTENSION, extension);
                }
                components.set(name, replacement);
                defs.forEach((defName, def) -> components.set(defName, convertSchema(def, context)));
                replaced = true;
            }
            return replaced;
        }

        /**
         * Moves the subschemas of the {@code $defs} of a schema, and of theirs, to components of their own, named
         * after the component of the schema and the name of the subschema, such as {@code Order_Item}, with a
         * number when another component has that name: an OpenAPI document has no {@code $defs} next to its
         * components, and its references are relative to the document.
         */
        private void hoistDefinitions(ObjectNode schema, String name, Map<String, JsonNode> defs) {
            if (schema.remove(DEFS) instanceof ObjectNode subschemas) {
                subschemas.properties().forEach(def -> {
                    String defName = definitionName(name, def.getKey());
                    defs.put(defName, def.getValue());
                    if (def.getValue() instanceof ObjectNode subschema) {
                        hoistDefinitions(subschema, defName, defs);
                    }
                });
            }
        }

        /**
         * @return The component of a subschema of {@code $defs}, whose name is reserved when it is first needed
         */
        private String definitionName(String owner, String def) {
            Definition definition = new Definition(owner, def);
            String name = definitions.get(definition);
            if (name == null) {
                String key = componentKey(owner + "_" + def);
                name = key;
                for (int i = 2; !isAvailable(name); i++) {
                    name = key + "_" + i;
                }
                definitions.put(definition, name);
            }
            return name;
        }

        private boolean isAvailable(String name) {
            return !components.has(name) && !componentsByClass.containsValue(name) && !definitions.containsValue(name);
        }

        /**
         * Converts a schema, or a boolean schema, which OpenAPI 3.0 has no support for.
         */
        private JsonNode convertSchema(JsonNode schema, Context context) {
            if (schema instanceof ObjectNode object) {
                return convert(object, context);
            }
            if (openApi30 && schema.isBoolean()) {
                ObjectNode object = components.objectNode();
                if (!schema.booleanValue()) {
                    object.putObject("not");
                }
                return object;
            }
            return schema;
        }

        /**
         * Converts a generated schema, of the 2020-12 dialect, to a schema of the components of an OpenAPI document.
         */
        private ObjectNode convert(ObjectNode schema, Context context) {
            JsonNode ref = schema.get(REF);
            if (ref != null && ref.isTextual()) {
                String rewritten = reference(ref.asText(), context);
                if (rewritten != null) {
                    schema.put(REF, rewritten);
                }
            }
            if (openApi30) {
                exclusiveBound(schema, "exclusiveMinimum", "minimum", true);
                exclusiveBound(schema, "exclusiveMaximum", "maximum", false);
                singleType(schema);
                JsonNode constant = schema.remove("const");
                if (constant != null) {
                    // an enum that the schema has already applies too
                    restrict(schema, "enum", schema.arrayNode().add(constant));
                }
            }
            JsonSchemaKeywords.replaceSubschemas(schema, (keyword, subschema) ->
                // additionalProperties is the only keyword of OpenAPI 3.0 that has boolean schemas
                "additionalProperties".equals(keyword) && subschema.isBoolean() ? subschema : convertSchema(subschema, context));
            return schema;
        }

        /**
         * @return The reference to the component of the schema that a reference of a generated schema points to,
         * or {@code null} to keep the reference
         */
        private @Nullable String reference(String ref, Context context) {
            int hash = ref.indexOf('#');
            String target = hash < 0 ? ref : ref.substring(0, hash);
            String fragment = hash < 0 ? "" : decodeFragment(ref.substring(hash + 1));
            if (!fragment.isEmpty() && !fragment.startsWith("/")) {
                // an anchor, which is not a pointer
                return null;
            }
            if (target.isEmpty()) {
                return pointer(context.component(), fragment);
            }
            URI id;
            try {
                id = context.id() == null ? URI.create(target) : URI.create(context.id()).resolve(target);
            } catch (IllegalArgumentException e) {
                return null;
            }
            Schema schema = generated.byId().get(id.toString());
            if (schema == null) {
                return null;
            }
            return pointer(component(schema.type()), fragment);
        }

        /**
         * @param component The component of the schema
         * @param fragment  The pointer, decoded, or an empty string
         * @return The reference to a pointer into the schema of a component, whose {@code $defs} are components
         */
        private String pointer(String component, String fragment) {
            String rest = fragment;
            String name = component;
            while (rest.startsWith("/" + DEFS + "/")) {
                String afterDefs = rest.substring(DEFS.length() + 2);
                int slash = afterDefs.indexOf('/');
                String def = pointerSegment(slash < 0 ? afterDefs : afterDefs.substring(0, slash));
                name = definitionName(name, def);
                rest = slash < 0 ? "" : afterDefs.substring(slash);
            }
            return COMPONENTS_PREFIX + name + encodeFragment(rest);
        }

        /**
         * @return The component of a type, added for the types that camel-openapi-java did not write a
         * component for
         */
        private String component(Class<?> type) {
            String name = componentsByClass.get(type.getName());
            if (name == null) {
                String nested = type.getName().substring(type.getName().lastIndexOf('.') + 1).replace('$', '.');
                List<String> candidates = List.of(type.getSimpleName(), componentKey(nested), componentKey(type.getName().replace('$', '.')));
                name = candidates.stream().filter(this::isAvailable).findFirst().orElse(null);
                for (int i = 2; name == null; i++) {
                    String candidate = componentKey(type.getName().replace('$', '.')) + i;
                    if (isAvailable(candidate)) {
                        name = candidate;
                    }
                }
                componentsByClass.put(type.getName(), name);
                pending.add(type.getName());
            }
            return name;
        }
    }

    /**
     * A subschema of {@code $defs}.
     *
     * @param owner The component of the schema that has the {@code $defs}
     * @param name  The name of the subschema
     */
    private record Definition(String owner, String name) {
    }

    /**
     * The schema a reference is in.
     *
     * @param component The component of the generated schema
     * @param id        The {@code $id} of the generated schema
     */
    private record Context(String component, @Nullable String id) {
    }

    /**
     * A generated schema.
     *
     * @param type   The type
     * @param id     Its {@code $id}
     * @param schema The schema
     */
    record Schema(Class<?> type, @Nullable String id, ObjectNode schema) {
    }

    /**
     * The generated schemas.
     *
     * @param byClass The schemas by the name of their type
     * @param byId    The schemas by their {@code $id}
     */
    record Generated(Map<String, Schema> byClass, Map<String, Schema> byId) {

        /**
         * @param schemas The schemas
         * @return The schemas by type and by {@code $id}
         */
        static Generated of(Collection<Schema> schemas) {
            Map<String, Schema> byClass = new HashMap<>();
            Map<String, Schema> byId = new HashMap<>();
            for (Schema schema : schemas) {
                byClass.put(schema.type().getName(), schema);
                if (schema.id() != null) {
                    try {
                        byId.putIfAbsent(URI.create(schema.id()).toString(), schema);
                    } catch (IllegalArgumentException e) {
                        // not a URI: not referenced
                    }
                }
            }
            return new Generated(Map.copyOf(byClass), Map.copyOf(byId));
        }
    }
}
