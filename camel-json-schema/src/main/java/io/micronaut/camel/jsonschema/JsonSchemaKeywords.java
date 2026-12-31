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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micronaut.core.annotation.Internal;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * The keywords of JSON Schema whose values are schemas, of the 2020-12 dialect and those before it. The values
 * of the others, such as {@code const}, {@code enum}, {@code default} and {@code examples}, are data, which can
 * look like a schema.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class JsonSchemaKeywords {

    private static final Set<String> SCHEMA = Set.of("items", "additionalItems", "unevaluatedItems", "contains", "additionalProperties",
        "unevaluatedProperties", "propertyNames", "not", "if", "then", "else", "contentSchema");
    private static final Set<String> SCHEMA_ARRAY = Set.of("allOf", "anyOf", "oneOf", "prefixItems", "items");
    private static final Set<String> SCHEMA_MAP = Set.of("properties", "patternProperties", "dependentSchemas", "dependencies", "$defs", "definitions");

    private JsonSchemaKeywords() {
    }

    /**
     * Replaces the direct subschemas of a schema.
     *
     * @param schema      The schema
     * @param replacement Returns the schema, or boolean schema, to use for the subschema of a keyword, which may
     *                    be the given one
     */
    static void replaceSubschemas(ObjectNode schema, BiFunction<String, JsonNode, JsonNode> replacement) {
        for (Map.Entry<String, JsonNode> entry : List.copyOf(schema.properties())) {
            String keyword = entry.getKey();
            JsonNode value = entry.getValue();
            if (SCHEMA.contains(keyword) && isSchema(value)) {
                schema.set(keyword, replacement.apply(keyword, value));
            } else if (SCHEMA_ARRAY.contains(keyword) && value instanceof ArrayNode elements) {
                replaceElements(elements, keyword, replacement);
            } else if (SCHEMA_MAP.contains(keyword) && value instanceof ObjectNode schemas) {
                replaceValues(schemas, keyword, replacement);
            }
        }
    }

    private static void replaceElements(ArrayNode schemas, String keyword, BiFunction<String, JsonNode, JsonNode> replacement) {
        for (int i = 0; i < schemas.size(); i++) {
            if (isSchema(schemas.get(i))) {
                schemas.set(i, replacement.apply(keyword, schemas.get(i)));
            }
        }
    }

    private static void replaceValues(ObjectNode schemas, String keyword, BiFunction<String, JsonNode, JsonNode> replacement) {
        for (Map.Entry<String, JsonNode> named : List.copyOf(schemas.properties())) {
            // the dependencies of a property can be a list of names
            if (isSchema(named.getValue())) {
                schemas.set(named.getKey(), replacement.apply(keyword, named.getValue()));
            }
        }
    }

    private static boolean isSchema(JsonNode node) {
        return node.isObject() || node.isBoolean();
    }
}
