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
import io.micronaut.context.annotation.Property;
import io.micronaut.core.io.ResourceLoader;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.spi.Resource;
import org.apache.camel.support.PluginHelper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "JsonSchemaResourceResolverTest")
class JsonSchemaResourceResolverTest {

    @Inject
    CamelContext camelContext;

    @Inject
    JsonSchemaTypes types;

    @Inject
    ResourceLoader resourceLoader;

    @ParameterizedTest
    @ValueSource(strings = {
        "../application.properties",
        "../../logback.xml",
        "orders/../../logback.xml",
        "..",
        "./order",
        "/etc/passwd",
        "file:/etc/passwd",
        "https://example.com/order.schema.json",
        "classpath:logback.xml",
        "orders\\..\\..\\logback.xml",
        "order\0.schema.json",
        "orders//order",
        ""
    })
    void rejectsNamesOutsideTheSchemas(String name) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> PluginHelper.getResourceLoader(camelContext).resolveResource("jsonschema:" + name));
        assertTrue(e.getMessage().contains("Invalid JSON schema name"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders/order", "order.schema.json", "Order_v1", "io.example.Order$Item"})
    void acceptsTypeNamesAndRelativePaths(String name) {
        assertFalse(PluginHelper.getResourceLoader(camelContext).resolveResource("jsonschema:" + name).exists());
    }

    @Test
    void bundlesTheSchemasOfTheReferencedTypes() throws Exception {
        Resource resource = PluginHelper.getResourceLoader(camelContext).resolveResource("jsonschema:" + JsonSchemaValidatorsTest.Parcel.class.getName());
        JsonNode schema;
        try (InputStream in = resource.getInputStream()) {
            schema = new ObjectMapper().readTree(in);
        }

        // the reference to the schema of the destination, by its $id URL, is a pointer to a copy of that schema
        assertEquals("#/$defs/parcel-destination", schema.at("/properties/to/$ref").asText(), schema::toString);
        JsonNode destination = schema.at("/$defs/parcel-destination");
        assertEquals("ParcelDestination", destination.path("title").asText(), schema::toString);
        assertFalse(destination.has("$id"), schema::toString);
        assertEquals(1, destination.at("/properties/city/minLength").asInt(), schema::toString);
    }

    @Test
    void hasTheLocationOfTheSchema() throws Exception {
        Resource resource = PluginHelper.getResourceLoader(camelContext).resolveResource("jsonschema:" + JsonSchemaValidatorsTest.Parcel.class.getName());
        String path = types.find(JsonSchemaValidatorsTest.Parcel.class.getName()).orElseThrow().resource();

        assertTrue(resource.getURL().toString().endsWith(path), path);
        assertEquals(resource.getURL().toURI(), resource.getURI());

        Resource unknown = PluginHelper.getResourceLoader(camelContext).resolveResource("jsonschema:unknown");
        assertNull(unknown.getURL());
        assertEquals("classpath:META-INF/schemas/unknown.schema.json", unknown.getURI().toString());
        assertThrows(FileNotFoundException.class, unknown::getInputStream);
    }

    @Test
    void bundlingKeepsTheOtherReferences() throws Exception {
        String schema = """
            {"$id": "https://example.com/root.json", "properties": {
               "self": {"$ref": "https://example.com/root.json#/$defs/size"},
               "local": {"$ref": "#/$defs/size"},
               "anchor": {"$ref": "%1$s#anchor"},
               "unknown": {"$ref": "https://example.com/unknown.json"},
               "invalid": {"$ref": "not a uri"},
               "to": {"$ref": "%1$s"},
               "city": {"$ref": "%1$s#/properties/city"}},
             "$defs": {"size": {"type": "integer"}, "parcel-destination": {"title": "another"}}}
            """.formatted(destinationId());

        JsonNode bundled = bundle(schema);

        JsonNode properties = bundled.path("properties");
        assertEquals("#/$defs/size", properties.at("/self/$ref").asText());
        assertEquals("#/$defs/size", properties.at("/local/$ref").asText());
        assertEquals(destinationId() + "#anchor", properties.at("/anchor/$ref").asText());
        assertEquals("https://example.com/unknown.json", properties.at("/unknown/$ref").asText());
        assertEquals("not a uri", properties.at("/invalid/$ref").asText());
        // the schema has a definition of that name already
        assertEquals("another", bundled.at("/$defs/parcel-destination/title").asText());
        assertEquals("#/$defs/parcel-destination-2", properties.at("/to/$ref").asText());
        assertEquals("#/$defs/parcel-destination-2/properties/city", properties.at("/city/$ref").asText());
        assertEquals("ParcelDestination", bundled.at("/$defs/parcel-destination-2/title").asText());
    }

    @Test
    void doesNotBundleWhatIsNoSchema() {
        for (String schema : List.of("not JSON", "true", "[]", "{\"type\": \"string\"}")) {
            byte[] bytes = schema.getBytes(StandardCharsets.UTF_8);
            assertSame(bytes, JsonSchemaBundler.of(types, resourceLoader).bundle(bytes), schema);
        }
    }

    private JsonNode bundle(String schema) throws IOException {
        return new ObjectMapper().readTree(JsonSchemaBundler.of(types, resourceLoader).bundle(schema.getBytes(StandardCharsets.UTF_8)));
    }

    private String destinationId() throws IOException {
        try (InputStream in = resourceLoader.getResourceAsStream(
            types.find(JsonSchemaValidatorsTest.Destination.class.getName()).orElseThrow().resource()).orElseThrow()) {
            return new ObjectMapper().readTree(in).path("$id").asText();
        }
    }

    @Test
    void bundlingKeepsTheLiteralDataOfASchema() throws Exception {
        String id = destinationId();
        String literal = "{\"$ref\":\"" + id + "\"}";
        // $ref is a property too, and its schema has a reference
        String schema = """
            {"const": %1$s, "enum": [%1$s], "default": %1$s, "examples": [%1$s],
             "properties": {"$ref": %1$s, "list": {"items": %1$s}}, "anyOf": [%1$s]}
            """.formatted(literal);

        JsonNode bundled = bundle(schema);

        for (String data : List.of("/const", "/enum/0", "/default", "/examples/0")) {
            assertEquals(literal, bundled.at(data).toString(), data);
        }
        for (String subschema : List.of("/properties/$ref", "/properties/list/items", "/anyOf/0")) {
            assertEquals("#/$defs/parcel-destination", bundled.at(subschema).path("$ref").asText(), subschema);
        }
    }
}
