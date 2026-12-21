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
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.spi.Resource;
import org.apache.camel.support.PluginHelper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "JsonSchemaResourceResolverTest")
class JsonSchemaResourceResolverTest {

    @Inject
    CamelContext camelContext;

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
}
