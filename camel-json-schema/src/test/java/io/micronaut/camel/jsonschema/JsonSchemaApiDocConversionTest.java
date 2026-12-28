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
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.core.util.Yaml;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.spi.RestApiProcessorFactory;
import org.apache.camel.support.DefaultExchange;
import org.apache.camel.support.service.ServiceHelper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The conversion of the generated schemas for the API documents of the REST DSL.
 */
@MicronautTest
@Property(name = "spec.name", value = "JsonSchemaApiDocTest")
@Property(name = "camel.rest.context-path", value = "/api")
class JsonSchemaApiDocConversionTest {

    private static final String BASE = "https://example.com/schemas/";
    private static final String PARCEL = JsonSchemaApiDocTest.Parcel.class.getName();

    @Inject
    CamelContext camelContext;

    @Inject
    RestApiProcessorFactory factory;

    @Test
    void replacesTheSchemasWhenCalledSynchronously() throws Exception {
        Processor processor = factory.createApiProcessor(camelContext, "/api-doc", camelContext.getRestConfiguration(), Map.of());
        ServiceHelper.startService(processor);
        Exchange exchange = new DefaultExchange(camelContext);

        processor.process(exchange);

        JsonNode parcel = Json.mapper().readTree(exchange.getMessage().getBody(byte[].class)).at("/components/schemas/Parcel");
        assertEquals("JsonSchemaApiDocTest.Parcel", parcel.path("title").asText(), parcel::toString);
        ServiceHelper.stopService(processor);
    }

    @Test
    void movesTheDefinitionsAndTheReferencedTypesToComponents() throws Exception {
        ObjectNode document = convert("3.1.0", "application/json");
        ObjectNode schemas = (ObjectNode) document.at("/components/schemas");

        JsonNode parcel = schemas.path("Parcel");
        assertFalse(parcel.has("$defs"), parcel::toString);
        assertEquals("#/components/schemas/Parcel_size", parcel.at("/properties/size/$ref").asText());
        assertEquals("#/components/schemas/Parcel_size", parcel.at("/properties/other/$ref").asText());
        assertEquals("#/components/schemas/Parcel_unit", schemas.at("/Parcel_size/properties/unit/$ref").asText());
        assertEquals("#/components/schemas/Parcel", parcel.at("/properties/parent/$ref").asText());
        assertEquals(List.of("cm", "in"), Json.mapper().convertValue(schemas.at("/Parcel_unit/enum"), List.class));
        // a type that camel-openapi-java did not write a component for gets one, with the generated schema
        assertEquals("#/components/schemas/Address", parcel.at("/properties/to/$ref").asText());
        assertEquals("#/components/schemas/Address/properties/city", parcel.at("/properties/city/$ref").asText());
        assertEquals("string", schemas.at("/Address/properties/city/type").asText(), schemas::toString);
        // the dialect of 2020-12 in OpenAPI 3.1
        assertEquals(List.of("string", "integer", "null"), Json.mapper().convertValue(parcel.at("/properties/note/type"), List.class));
    }

    @Test
    void convertsTheTypesToOpenApi30() throws Exception {
        JsonNode note = convert("3.0.3", "application/json").at("/components/schemas/Parcel/properties/note");

        assertFalse(note.has("type"), note::toString);
        assertEquals(Map.of("anyOf", List.of(Map.of("type", "string", "nullable", true), Map.of("type", "integer"))),
            Json.mapper().convertValue(note, Map.class));
        assertTrue(accepts30(note, "null"));
        assertTrue(accepts30(note, "\"fragile\""));
        assertTrue(accepts30(note, "1"));
        assertFalse(accepts30(note, "true"));
    }

    @Test
    void convertsTheNullTypeToOpenApi30() throws Exception {
        for (String type : List.of("\"null\"", "[\"null\"]")) {
            JsonNode schema = convert30("{\"properties\": {\"p\": {\"anyOf\": [{\"type\": \"integer\"}, {\"type\": %s}]}}}".formatted(type))
                .at("/components/schemas/Parcel/properties/p");

            assertTrue(accepts30(schema, "null"), schema::toString);
            assertTrue(accepts30(schema, "1"), schema::toString);
            assertFalse(accepts30(schema, "\"text\""), schema::toString);
        }
    }

    @Test
    void keepsTheStricterBoundInOpenApi30() throws Exception {
        JsonNode properties = convert30("""
            {"properties": {
               "inclusiveMinimum": {"minimum": 10, "exclusiveMinimum": 0},
               "exclusiveMinimum": {"minimum": 0, "exclusiveMinimum": 10},
               "equalMinimum": {"minimum": 10, "exclusiveMinimum": 10},
               "inclusiveMaximum": {"maximum": 10, "exclusiveMaximum": 20},
               "exclusiveMaximum": {"maximum": 20, "exclusiveMaximum": 10.0},
               "onlyExclusive": {"exclusiveMinimum": 1, "exclusiveMaximum": 9}
             }}
            """).at("/components/schemas/Parcel/properties");

        assertEquals("{\"minimum\":10}", properties.path("inclusiveMinimum").toString());
        assertEquals("{\"minimum\":10,\"exclusiveMinimum\":true}", properties.path("exclusiveMinimum").toString());
        assertEquals("{\"minimum\":10,\"exclusiveMinimum\":true}", properties.path("equalMinimum").toString());
        assertEquals("{\"maximum\":10}", properties.path("inclusiveMaximum").toString());
        assertEquals("{\"maximum\":10.0,\"exclusiveMaximum\":true}", properties.path("exclusiveMaximum").toString());
        assertEquals(Json.mapper().readTree("{\"minimum\": 1, \"exclusiveMinimum\": true, \"maximum\": 9, \"exclusiveMaximum\": true}"),
            properties.path("onlyExclusive"));
    }

    @Test
    void definitionsDoNotReplaceOtherComponents() throws Exception {
        String schema = """
            {"properties": {"size": {"$ref": "#/$defs/size"}, "a": {"$ref": "#/$defs/a%20b"}, "b": {"$ref": "#/$defs/a_b"}},
             "$defs": {"size": {"title": "generated"}, "a b": {"title": "first"}, "a_b": {"title": "second"}}}
            """;
        ObjectNode document = convertParcel("3.1.0", schema, ", \"Parcel_size\": {\"title\": \"unrelated\"}");
        JsonNode schemas = document.at("/components/schemas");

        assertEquals("unrelated", schemas.at("/Parcel_size/title").asText(), schemas::toString);
        assertEquals("generated", referenced(document, "/size").path("title").asText(), schemas::toString);
        assertEquals("first", referenced(document, "/a").path("title").asText(), schemas::toString);
        assertEquals("second", referenced(document, "/b").path("title").asText(), schemas::toString);
    }

    @Test
    void readsPercentEncodedReferences() throws Exception {
        String schema = """
            {"properties": {
               "encoded": {"$ref": "#/%24defs/50%25%20off~1%C3%A9t%C3%A9"},
               "raw": {"$ref": "#/$defs/50% off~1\u00e9t\u00e9"},
               "nested": {"$ref": "#/$defs/a+b/properties/unit%20price"},
               "composed": {"$ref": "#/$defs/a+b/properties/caf%C3%A9"},
               "decomposed": {"$ref": "#/$defs/a+b/properties/cafe%CC%81"}},
             "$defs": {"50% off/\u00e9t\u00e9": {"title": "sale"}, "a+b": {"properties": {"unit price": {"title": "price"}, "caf\u00e9": {}, "cafe\u0301": {}}}}}
            """;
        ObjectNode document = convertParcel("3.1.0", schema, "");
        JsonNode properties = document.at("/components/schemas/Parcel/properties");

        assertEquals("sale", referenced(document, "/encoded").path("title").asText(), document::toString);
        assertEquals("sale", referenced(document, "/raw").path("title").asText(), document::toString);
        // what follows the name of the definition stays encoded, as the reference is a URI
        assertEquals("#/components/schemas/Parcel_a_b/properties/unit%20price", properties.at("/nested/$ref").asText());
        assertEquals("#/components/schemas/Parcel_a_b/properties/caf%C3%A9", properties.at("/composed/$ref").asText());
        assertEquals("#/components/schemas/Parcel_a_b/properties/cafe%CC%81", properties.at("/decomposed/$ref").asText());
        assertEquals("price", document.at("/components/schemas/Parcel_a_b/properties/unit price/title").asText(), document::toString);
    }

    @Test
    void aConstantOfOpenApi30KeepsTheOtherValuesOut() throws Exception {
        JsonNode properties = convert30("""
            {"properties": {
               "none": {"type": "null", "const": "x"},
               "null": {"type": "null", "const": null},
               "one": {"enum": ["x", "y"], "const": "x"},
               "excluded": {"enum": ["y"], "const": "x"},
               "text": {"type": "string", "const": "x"}
             }}
            """).at("/components/schemas/Parcel/properties");

        assertFalse(accepts30(properties.path("none"), "\"x\""), properties::toString);
        assertFalse(accepts30(properties.path("none"), "null"), properties::toString);
        assertTrue(accepts30(properties.path("null"), "null"), properties::toString);
        assertFalse(accepts30(properties.path("null"), "\"x\""), properties::toString);
        assertTrue(accepts30(properties.path("one"), "\"x\""), properties::toString);
        assertFalse(accepts30(properties.path("one"), "\"y\""), properties::toString);
        assertFalse(accepts30(properties.path("excluded"), "\"x\""), properties::toString);
        assertFalse(accepts30(properties.path("excluded"), "\"y\""), properties::toString);
        assertEquals("{\"type\":\"string\",\"enum\":[\"x\"]}", properties.path("text").toString());
    }

    @Test
    void keepsTheBooleanDefinitions() throws Exception {
        String schema = """
            {"properties": {"disabled": {"$ref": "#/$defs/disabled"}, "any": {"$ref": "#/$defs/any"}, "never": false},
             "additionalProperties": false,
             "$defs": {"disabled": false, "any": true}}
            """;

        ObjectNode document31 = convertParcel("3.1.0", schema, "");
        assertEquals("false", referenced(document31, "/disabled").toString());
        assertEquals("true", referenced(document31, "/any").toString());
        assertEquals("false", document31.at("/components/schemas/Parcel/properties/never").toString());

        // a schema of OpenAPI 3.0 is an object, except that of the additional properties
        ObjectNode document30 = convertParcel("3.0.3", schema, "");
        assertEquals("{\"not\":{}}", referenced(document30, "/disabled").toString());
        assertEquals("{}", referenced(document30, "/any").toString());
        assertEquals("{\"not\":{}}", document30.at("/components/schemas/Parcel/properties/never").toString());
        assertEquals("false", document30.at("/components/schemas/Parcel/additionalProperties").toString());
    }

    @Test
    void keepsTheLiteralDataOfASchema() throws Exception {
        JsonNode parcel = convert30("{\"properties\": {\"p\": {\"enum\": [{\"$ref\": \"#/$defs/size\", \"type\": [\"string\", \"null\"]}]}}}")
            .at("/components/schemas/Parcel");

        assertEquals("{\"$ref\":\"#/$defs/size\",\"type\":[\"string\",\"null\"]}", parcel.at("/properties/p/enum/0").toString());
    }

    @Test
    void readsYamlDocumentsWhateverTheCaseOfTheirContentType() throws Exception {
        ObjectNode document = convert("3.0.3", "application/YAML");

        assertEquals("#/components/schemas/Address", document.at("/components/schemas/Parcel/properties/to/$ref").asText());
    }

    private static JsonNode referenced(ObjectNode document, String property) {
        String ref = document.at("/components/schemas/Parcel/properties" + property + "/$ref").asText();
        return document.at(ref.substring(1));
    }

    /**
     * @return Whether a schema of OpenAPI 3.0 accepts a value
     */
    private static boolean accepts30(JsonNode schema, String value) {
        return SchemaRegistry.withDialect(Dialects.getOpenApi30()).getSchema(schema.toString(), InputFormat.JSON)
            .validate(value, InputFormat.JSON).isEmpty();
    }

    private ObjectNode convert30(String schema) throws Exception {
        return convertParcel("3.0.3", schema, "");
    }

    private ObjectNode convertParcel(String version, String schema, String otherComponents) throws Exception {
        JsonSchemaRestApiProcessorFactory schemaFactory = assertInstanceOf(JsonSchemaRestApiProcessorFactory.class, factory);
        String document = """
            {"openapi": "%s", "components": {"schemas": {"Parcel": {"type": "object", "x-className": {"format": "%s"}}%s}}}
            """.formatted(version, PARCEL, otherComponents);
        JsonSchemaRestApiProcessorFactory.Generated generated = JsonSchemaRestApiProcessorFactory.Generated.of(List.of(
            new JsonSchemaRestApiProcessorFactory.Schema(JsonSchemaApiDocTest.Parcel.class, null, (ObjectNode) Json.mapper().readTree(schema))));

        return (ObjectNode) Json.mapper().readTree(
            schemaFactory.replaceSchemas(document.getBytes(StandardCharsets.UTF_8), "application/json", generated));
    }

    private ObjectNode convert(String version, String contentType) throws Exception {
        JsonSchemaRestApiProcessorFactory schemaFactory = assertInstanceOf(JsonSchemaRestApiProcessorFactory.class, factory);
        ObjectNode parcel = (ObjectNode) Json.mapper().readTree("""
            {"$id": "%sparcel.schema.json", "$schema": "https://json-schema.org/draft/2020-12/schema", "type": "object",
             "properties": {
               "to": {"$ref": "address.schema.json"},
               "city": {"$ref": "address.schema.json#/properties/city"},
               "size": {"$ref": "#/$defs/size"},
               "other": {"$ref": "%sparcel.schema.json#/$defs/size"},
               "parent": {"$ref": "#"},
               "note": {"type": ["string", "integer", "null"]}
             },
             "$defs": {
               "size": {"type": "object", "properties": {"unit": {"$ref": "#/$defs/unit"}}},
               "unit": {"enum": ["cm", "in"]}
             }}
            """.formatted(BASE, BASE));
        ObjectNode address = (ObjectNode) Json.mapper().readTree("""
            {"$id": "%saddress.schema.json", "type": "object", "properties": {"city": {"type": "string"}}}
            """.formatted(BASE));
        JsonSchemaRestApiProcessorFactory.Generated generated = JsonSchemaRestApiProcessorFactory.Generated.of(List.of(
            new JsonSchemaRestApiProcessorFactory.Schema(JsonSchemaApiDocTest.Parcel.class, BASE + "parcel.schema.json", parcel),
            new JsonSchemaRestApiProcessorFactory.Schema(JsonSchemaApiDocTest.Address.class, BASE + "address.schema.json", address)));
        String document = """
            {"openapi": "%s", "info": {"title": "Parcels"},
             "components": {"schemas": {"Parcel": {"type": "object", "x-className": {"format": "%s"}}}}}
            """.formatted(version, PARCEL);
        boolean yaml = contentType.toLowerCase().contains("yaml");
        byte[] body = yaml
            ? Yaml.mapper().writeValueAsBytes(Json.mapper().readTree(document))
            : document.getBytes(StandardCharsets.UTF_8);

        byte[] converted = schemaFactory.replaceSchemas(body, contentType, generated);

        return (ObjectNode) (yaml ? Yaml.mapper() : Json.mapper()).readTree(converted);
    }
}
