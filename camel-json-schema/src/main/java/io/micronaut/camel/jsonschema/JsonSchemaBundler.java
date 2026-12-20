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
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.ResourceLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Bundles a generated JSON schema with the generated schemas it references, so that a JSON schema validator
 * reads them from the classpath rather than from the network. Micronaut JSON Schema gives each schema an
 * absolute {@code $id}, by default under {@code http://localhost:8080/schemas/}, and references the schema
 * of another {@code @JsonSchema} type by that {@code $id}: the NetworkNT library of {@code camel-json-validator}
 * fetches such a reference over HTTP. The bundled schema has a copy of each referenced schema under
 * {@code $defs}, and its references to them are pointers into the document. References to other schemas are
 * kept as they are.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class JsonSchemaBundler {

    private static final Logger LOG = LoggerFactory.getLogger(JsonSchemaBundler.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String REF = "$ref";
    private static final String ID = "$id";
    private static final String DEFS = "$defs";

    private final Map<URI, Schema> schemasById;

    private JsonSchemaBundler(Map<URI, Schema> schemasById) {
        this.schemasById = schemasById;
    }

    /**
     * @param types          The {@code @JsonSchema} types
     * @param resourceLoader The loader of their schemas
     * @return A bundler of the schemas of the types
     */
    static JsonSchemaBundler of(JsonSchemaTypes types, ResourceLoader resourceLoader) {
        Map<URI, Schema> schemas = new HashMap<>();
        for (JsonSchemaTypes.JsonSchemaType type : types.types()) {
            Optional<InputStream> stream = resourceLoader.getResourceAsStream(type.resource());
            if (stream.isEmpty()) {
                continue;
            }
            try (InputStream in = stream.get()) {
                if (MAPPER.readTree(in) instanceof ObjectNode schema) {
                    URI id = id(schema);
                    if (id != null) {
                        schemas.putIfAbsent(id, new Schema(type.schemaName(), schema));
                    }
                }
            } catch (IOException | IllegalArgumentException e) {
                LOG.warn("Failed to read the JSON schema {} of {}: {}", type.resource(), type.type().getName(), e.getMessage());
            }
        }
        return new JsonSchemaBundler(Map.copyOf(schemas));
    }

    /**
     * @param schema A schema
     * @return The schema with a copy of the generated schemas it references, or the schema as it is when it
     * references none or is not a JSON object, for the validator to report
     */
    byte[] bundle(byte[] schema) {
        JsonNode parsed;
        try {
            parsed = schemasById.isEmpty() ? null : MAPPER.readTree(schema);
        } catch (IOException e) {
            return schema;
        }
        if (!(parsed instanceof ObjectNode root)) {
            return schema;
        }
        Bundle bundle = new Bundle(root, id(root));
        bundle.rewrite(root, bundle.rootId, "");
        if (!bundle.changed) {
            return schema;
        }
        while (!bundle.pending.isEmpty()) {
            Pending next = bundle.pending.poll();
            bundle.rewrite(next.schema(), next.id(), "/" + DEFS + "/" + pointerSegment(next.key()));
        }
        if (!bundle.embedded.isEmpty()) {
            ObjectNode defs = root.get(DEFS) instanceof ObjectNode existing ? existing : root.putObject(DEFS);
            bundle.embedded.forEach(defs::set);
        }
        try {
            return MAPPER.writeValueAsBytes(root);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static @Nullable URI id(ObjectNode schema) {
        JsonNode id = schema.get(ID);
        if (id == null || !id.isTextual()) {
            return null;
        }
        try {
            return URI.create(id.asText());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String pointerSegment(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }

    /**
     * The state of the bundling of one schema.
     */
    private final class Bundle {

        private final @Nullable URI rootId;
        private final Set<String> keys = new HashSet<>();
        private final Map<URI, String> keysById = new HashMap<>();
        private final Map<String, ObjectNode> embedded = new LinkedHashMap<>();
        private final Deque<Pending> pending = new ArrayDeque<>();
        private boolean changed;

        Bundle(ObjectNode root, @Nullable URI rootId) {
            this.rootId = rootId;
            if (root.get(DEFS) instanceof ObjectNode defs) {
                defs.fieldNames().forEachRemaining(keys::add);
            }
        }

        /**
         * Rewrites the references of a schema of the bundle.
         *
         * @param node   The schema, or a part of it
         * @param base   The {@code $id} of the schema, which its references are relative to
         * @param prefix The pointer to the schema in the bundle, empty for the root schema
         */
        void rewrite(JsonNode node, @Nullable URI base, String prefix) {
            if (node instanceof ObjectNode object) {
                JsonNode ref = object.get(REF);
                if (ref != null && ref.isTextual()) {
                    String rewritten = rewrite(ref.asText(), base, prefix);
                    if (rewritten != null) {
                        object.put(REF, rewritten);
                        changed = true;
                    }
                }
                object.properties().forEach(entry -> {
                    if (!REF.equals(entry.getKey())) {
                        rewrite(entry.getValue(), base, prefix);
                    }
                });
            } else if (node.isArray()) {
                node.forEach(element -> rewrite(element, base, prefix));
            }
        }

        private @Nullable String rewrite(String ref, @Nullable URI base, String prefix) {
            int hash = ref.indexOf('#');
            String target = hash < 0 ? ref : ref.substring(0, hash);
            String fragment = hash < 0 ? "" : ref.substring(hash + 1);
            if (!fragment.isEmpty() && !fragment.startsWith("/")) {
                // an anchor, which is not a pointer
                return null;
            }
            if (target.isEmpty()) {
                // a pointer into the same schema: that schema is now under the prefix
                return prefix.isEmpty() ? null : "#" + prefix + fragment;
            }
            URI id;
            try {
                id = base == null ? URI.create(target) : base.resolve(target);
            } catch (IllegalArgumentException e) {
                return null;
            }
            if (id.equals(rootId)) {
                return "#" + fragment;
            }
            Schema schema = schemasById.get(id);
            if (schema == null) {
                return null;
            }
            String key = keysById.computeIfAbsent(id, i -> embed(i, schema));
            return "#/" + DEFS + "/" + pointerSegment(key) + fragment;
        }

        private String embed(URI id, Schema schema) {
            String key = schema.name();
            for (int i = 2; keys.contains(key); i++) {
                key = schema.name() + "-" + i;
            }
            keys.add(key);
            ObjectNode copy = schema.schema().deepCopy();
            copy.remove(ID);
            copy.remove("$schema");
            embedded.put(key, copy);
            pending.add(new Pending(id, key, copy));
            return key;
        }
    }

    /**
     * A generated schema.
     *
     * @param name   The name of the schema
     * @param schema The schema
     */
    private record Schema(String name, ObjectNode schema) {
    }

    /**
     * A copy of a schema in the bundle whose references are still to be rewritten.
     *
     * @param id     The {@code $id} of the schema
     * @param key    Its key under {@code $defs}
     * @param schema The copy
     */
    private record Pending(URI id, String key, ObjectNode schema) {
    }
}
