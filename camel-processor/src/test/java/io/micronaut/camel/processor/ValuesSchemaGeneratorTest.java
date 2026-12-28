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

import org.apache.camel.catalog.DefaultCamelCatalog;
import org.apache.camel.tooling.model.BaseOptionModel;
import org.apache.camel.tooling.model.ComponentModel;
import org.apache.camel.tooling.model.MainModel;
import org.apache.camel.util.json.Jsoner;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ValuesSchemaGeneratorTest {

    private final DefaultCamelCatalog catalog = new DefaultCamelCatalog(true);

    @Test
    void listsThePossibleValuesOfComponentOptions() {
        ComponentModel kafka = catalog.componentModel("kafka");
        Map<String, BaseOptionModel> options = ConfigurationGenerator.options(List.copyOf(kafka.getComponentOptions()), BaseOptionModel::getName);
        String schema = ValuesSchemaGenerator.schema("test.KafkaComponentConfiguration", "camel.component.kafka", options);

        assertTrue(schema.contains("\"x-micronaut\":{\"prefix\":\"camel.component.kafka\",\"type\":\"test.KafkaComponentConfiguration\""), schema);
        assertTrue(schema.contains("\"auto-offset-reset\":{\"type\":\"string\",\"enum\":[\"latest\",\"earliest\",\"none\"]"), schema);
        assertTrue(schema.contains("\"x-micronaut-path\":\"camel.component.kafka.auto-offset-reset\""), schema);
        // booleans are not listed
        assertFalse(schema.contains("\"allow-manual-commit\""), schema);
    }

    @Test
    void listsTheValuesOfEnumOptionsAsStrings() {
        ComponentModel jms = catalog.componentModel("jms");
        Map<String, BaseOptionModel> options = ConfigurationGenerator.options(List.copyOf(jms.getComponentOptions()), BaseOptionModel::getName);
        String schema = ValuesSchemaGenerator.schema("test.JmsComponentConfiguration", "camel.component.jms", options);

        // an enum option of an int type is a String property, as Camel converts the value
        assertTrue(schema.contains("\"priority\":{\"type\":\"string\",\"enum\":[\"1\",\"2\",\"3\",\"4\",\"5\",\"6\",\"7\",\"8\",\"9\"]"), schema);
    }

    @Test
    void listsThePossibleValuesOfMainOptions() {
        List<MainModel.MainOptionModel> main = CamelConfigVisitor.mainGroups(catalog.mainModel()).get("camel.main");
        String schema = ValuesSchemaGenerator.schema("test.CamelMainConfiguration", "camel.main",
            ConfigurationGenerator.options(main, option -> option.getName().substring("camel.main.".length())));

        assertTrue(schema.contains("\"jmx-management-statistics-level\":{\"type\":\"string\",\"enum\":[\"Extended\",\"Default\",\"RoutesOnly\",\"Off\"]"), schema);
    }

    @Test
    void writesOnlyFiniteNumbersAsNumbers() throws Exception {
        ComponentModel.ComponentOptionModel ratio = option("ratio", "number", List.of(" 0.5 ", "1", "NaN", "Infinity", "-Infinity", "1d"));
        ComponentModel.ComponentOptionModel limit = option("limit", "integer", List.of("10", " 20", "unlimited", "1.5"));
        String schema = ValuesSchemaGenerator.schema("test.TestConfiguration", "camel.component.test",
            Map.of("ratio", ratio, "limit", limit));

        // valid JSON: NaN and Infinity are not JSON numbers
        assertInstanceOf(Map.class, Jsoner.deserialize(schema), schema);
        assertTrue(schema.contains("\"ratio\":{\"type\":[\"number\",\"string\"],\"enum\":[0.5,1,\"NaN\",\"Infinity\",\"-Infinity\",\"1d\"]"), schema);
        assertTrue(schema.contains("\"limit\":{\"type\":[\"integer\",\"string\"],\"enum\":[10,20,\"unlimited\",\"1.5\"]"), schema);
    }

    @Test
    void escapesTheValues() throws Exception {
        List<String> values = List.of("a\"b", "c\\d", "\n\r\t", "\u0001");
        String schema = ValuesSchemaGenerator.schema("test.TestConfiguration", "camel.component.test",
            Map.of("separator", option("separator", "string", values)));

        Map<?, ?> properties = (Map<?, ?>) ((Map<?, ?>) Jsoner.deserialize(schema)).get("properties");
        assertEquals(values, ((Map<?, ?>) properties.get("separator")).get("enum"), schema);
    }

    @Test
    void acceptsAListOfTheValuesOfAListOption() {
        ComponentModel.ComponentOptionModel list = option("modes", "array", List.of("a", "b"));
        ComponentModel.ComponentOptionModel map = option("others", "object", List.of("a", "b"));
        map.setJavaType("java.util.Map<java.lang.String, java.lang.String>");
        String schema = ValuesSchemaGenerator.schema("test.TestConfiguration", "camel.component.test", Map.of("modes", list, "others", map));

        assertTrue(schema.contains("\"modes\":{\"anyOf\":[{\"type\":\"string\"},{\"type\":\"array\",\"items\":{\"type\":\"string\",\"enum\":[\"a\",\"b\"]}}]"), schema);
        assertFalse(schema.contains("\"others\""), schema);
    }

    @Test
    void keepsTheTypeOfNumericValues() {
        String schema = ValuesSchemaGenerator.schema("test.TestConfiguration", "camel.component.test",
            Map.of("level", option("level", "integer", List.of("1", "2"))));

        assertTrue(schema.contains("\"level\":{\"type\":\"integer\",\"enum\":[1,2]"), schema);
    }

    @Test
    void hyphenatesThePrefixOfCamelCaseExtensions() {
        assertEquals("camel.language.exchange-property", CamelKind.LANGUAGE.prefix("exchangeProperty"));
        assertEquals("camel.dataformat.snake-yaml", CamelKind.DATAFORMAT.prefix("snakeYaml"));
        assertEquals("camel.dataformat.mime-multipart", CamelKind.DATAFORMAT.prefix("mimeMultipart"));
        assertEquals("camel.component.aws2-s3", CamelKind.COMPONENT.prefix("aws2-s3"));

        String schema = ValuesSchemaGenerator.schema("test.ExchangePropertyLanguageConfiguration", "camel.language.exchangeProperty",
            Map.of("mode", option("mode", "string", List.of("a", "b"))));

        // the prefix of the schema that Micronaut writes for the configuration class
        assertTrue(schema.contains("\"x-micronaut\":{\"prefix\":\"camel.language.exchange-property\""), schema);
        assertTrue(schema.contains("\"x-micronaut-path\":\"camel.language.exchange-property.mode\""), schema);
    }

    private static ComponentModel.ComponentOptionModel option(String name, String type, List<String> values) {
        ComponentModel.ComponentOptionModel option = new ComponentModel.ComponentOptionModel();
        option.setName(name);
        option.setType(type);
        option.setJavaType("integer".equals(type) ? "int" : "number".equals(type) ? "double" : "java.lang.String");
        option.setEnums(values);
        return option;
    }

    @Test
    void hasNoSchemaWithoutPossibleValues() {
        ComponentModel direct = catalog.componentModel("direct");
        assertNull(ValuesSchemaGenerator.schema("test.DirectComponentConfiguration", "camel.component.direct",
            ConfigurationGenerator.options(List.copyOf(direct.getComponentOptions()), BaseOptionModel::getName)));
    }
}
