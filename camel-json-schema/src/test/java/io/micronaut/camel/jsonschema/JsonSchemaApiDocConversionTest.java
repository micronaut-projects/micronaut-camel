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
        assertTrue(note.path("nullable").asBoolean(), note::toString);
        assertEquals(Map.of("anyOf", List.of(Map.of("type", "string"), Map.of("type", "integer")), "nullable", true),
            Json.mapper().convertValue(note, Map.class));
    }

    @Test
    void readsYamlDocumentsWhateverTheCaseOfTheirContentType() throws Exception {
        ObjectNode document = convert("3.0.3", "application/YAML");

        assertEquals("#/components/schemas/Address", document.at("/components/schemas/Parcel/properties/to/$ref").asText());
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
