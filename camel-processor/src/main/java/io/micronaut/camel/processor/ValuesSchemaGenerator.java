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
package io.micronaut.camel.processor;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import org.apache.camel.tooling.model.BaseOptionModel;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generates the JSON schema of the values of the Camel options that the catalog lists the possible values of,
 * such as {@code auto-offset-reset} of {@code camel.component.kafka}, as a complement to the configuration
 * schema that Micronaut writes for a generated {@code @ConfigurationProperties} class: Micronaut writes the
 * {@code enum} keyword only for properties of an enum type, while the generated classes keep the types of
 * Camel, often {@code String}. The schema has the prefix of the class, so the Micronaut JSON Schema
 * configuration validator validates the values with both schemas; it accepts any other property, which the
 * schema of the class validates.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class ValuesSchemaGenerator {

    /**
     * The folder of the configuration schemas, under {@code META-INF}.
     */
    static final String SCHEMAS = "micronaut-configuration-schemas/";
    /**
     * The suffix of the generated schemas, after the name of the configuration class.
     */
    static final String SUFFIX = ".values.json";
    private static final String STRING = "string";

    private ValuesSchemaGenerator() {
    }

    /**
     * @param className   The name of the generated configuration class
     * @param classPrefix Its prefix, written in kebab case as Micronaut writes it in the schema of the class
     * @param options     The options of the class, by property name
     * @return The schema, or {@code null} when no option has a list of values
     */
    static @Nullable String schema(String className, String classPrefix, Map<String, ? extends BaseOptionModel> options) {
        // Micronaut hyphenates the prefix of the configuration metadata, such as camel.language.exchange-property
        String prefix = Names.kebabPrefix(classPrefix);
        Map<String, String> properties = new LinkedHashMap<>();
        options.forEach((name, option) -> {
            if (hasValues(option)) {
                String property = NameUtils.hyphenate(name);
                properties.put(property, property(prefix + "." + property, option));
            }
        });
        if (properties.isEmpty()) {
            return null;
        }
        StringBuilder json = new StringBuilder("{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\"");
        json.append(",\"$id\":").append(string("urn:micronaut:config:" + className + ":values"))
            .append(",\"title\":").append(string(className + " values"))
            .append(",\"description\":").append(string("The possible values of the options under " + prefix + ", from the Camel catalog."))
            .append(",\"x-micronaut\":{\"prefix\":").append(string(prefix))
            .append(",\"type\":").append(string(className))
            .append(",\"kind\":\"configuration-properties\"}")
            .append(",\"type\":\"object\",\"properties\":{");
        boolean first = true;
        for (Map.Entry<String, String> property : properties.entrySet()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append(string(property.getKey())).append(':').append(property.getValue());
        }
        // the other options are those of the schema of the class: unknown options are reported for that one only
        return json.append("},\"additionalProperties\":{}}").toString();
    }

    /**
     * @return Whether the schema has the option: a single value or a list of values that the catalog lists
     */
    private static boolean hasValues(BaseOptionModel option) {
        List<String> values = option.getEnums();
        if (values == null || values.isEmpty() || "boolean".equals(option.getType()) || option.isMultiValue()) {
            return false;
        }
        String javaType = javaType(option);
        return !javaType.startsWith("java.util.Map") && !javaType.startsWith("java.util.Properties");
    }

    /**
     * @param path   The configuration property of the option
     * @param option The option
     * @return The schema of the option
     */
    private static String property(String path, BaseOptionModel option) {
        String valueType = "integer".equals(option.getType()) || "number".equals(option.getType()) ? option.getType() : STRING;
        List<String> literals = option.getEnums().stream().map(value -> value(value, valueType)).toList();
        // a value that is not a number, such as unlimited for an integer option, is a string
        boolean mixed = !STRING.equals(valueType) && literals.stream().anyMatch(literal -> literal.startsWith("\""));
        String values = "\"type\":" + (mixed ? "[" + string(valueType) + ",\"string\"]" : string(valueType))
            + ",\"enum\":[" + String.join(",", literals) + "]";
        if (isList(option)) {
            // a comma separated list of values, or a list
            values = "\"anyOf\":[{\"type\":\"string\"},{\"type\":\"array\",\"items\":{" + values + "}}]";
        }
        return "{" + values + ",\"x-micronaut-path\":" + string(path) + "}";
    }

    private static boolean isList(BaseOptionModel option) {
        String javaType = javaType(option);
        return "array".equals(option.getType()) || javaType.startsWith("java.util.List")
            || javaType.startsWith("java.util.Set") || javaType.startsWith("java.util.Collection");
    }

    private static String javaType(BaseOptionModel option) {
        return option.getJavaType() == null ? "" : option.getJavaType();
    }

    /**
     * A value of the enum keyword: a JSON number for a value of a numeric option that is a finite decimal
     * number, and else a JSON string. {@code NaN}, {@code Infinity} and Java literals such as {@code 1d} or
     * {@code 0x10} are no JSON numbers.
     *
     * @param value The value from the catalog
     * @param type  The JSON type of the option
     * @return The JSON value
     */
    static String value(String value, String type) {
        if (!STRING.equals(type)) {
            String number = value.trim();
            try {
                return "integer".equals(type) ? new BigInteger(number).toString() : new BigDecimal(number).toString();
            } catch (NumberFormatException e) {
                // not a number after all
            }
        }
        return string(value);
    }

    private static String string(String value) {
        StringBuilder result = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> {
                    if (c < 0x20) {
                        result.append(String.format("\\u%04x", (int) c));
                    } else {
                        result.append(c);
                    }
                }
            }
        }
        return result.append('"').toString();
    }
}
