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

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.jsonschema.JsonSchema;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.Exchange;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.ValidationException;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.apache.camel.converter.stream.InputStreamCache;
import org.apache.camel.spi.DataType;
import org.apache.camel.spi.Resource;
import org.apache.camel.spi.Validator;
import org.apache.camel.support.DefaultExchange;
import org.apache.camel.support.PluginHelper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "JsonSchemaValidatorsTest")
class JsonSchemaValidatorsTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Test
    void validatesTheInputAgainstTheSchemaOfItsType() throws Exception {
        MockEndpoint shipped = camelContext.getEndpoint("mock:shipped", MockEndpoint.class);
        shipped.expectedBodiesReceived(new Shipment("S1", 12));

        producerTemplate.sendBody("direct:ship", "{\"id\":\"S1\",\"weight\":12}");

        shipped.assertIsSatisfied();
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody("direct:ship", "{\"id\":\"\",\"weight\":-1}"));
        JsonSchemaValidationException validation = assertInstanceOf(JsonSchemaValidationException.class, e.getCause());
        assertEquals(Shipment.class, validation.getType());
        assertEquals(2, validation.getErrors().size(), validation.getErrors().toString());
    }

    @Test
    void theExceptionKeepsItsTypeAndErrorsWhenSerialized() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(new JsonSchemaValidationException(new DefaultExchange(camelContext), Shipment.class, List.of("invalid")));
        }

        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            JsonSchemaValidationException read = assertInstanceOf(JsonSchemaValidationException.class, in.readObject());
            assertEquals(Shipment.class, read.getType());
            assertEquals(List.of("invalid"), read.getErrors());
        }
    }

    @Test
    void validatesTheOutputAgainstTheSchemaOfItsType() {
        assertEquals(new Shipment("S2", 3), producerTemplate.requestBodyAndHeader("direct:quote", null, "weight", 3));
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.requestBodyAndHeader("direct:quote", null, "weight", 0));
        assertInstanceOf(JsonSchemaValidationException.class, e.getCause());
    }

    @Test
    void validatesATitledTypeReferencingTheSchemaOfAnotherType() throws Exception {
        MockEndpoint consigned = camelContext.getEndpoint("mock:consigned", MockEndpoint.class);
        consigned.expectedMessageCount(1);

        producerTemplate.sendBody("direct:consign", "{\"reference\":\"C1\",\"shipments\":[{\"id\":\"S1\",\"weight\":12}]}");
        consigned.assertIsSatisfied();

        // the error is in the schema of Shipment, which the schema of Consignment references by its classpath URI
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody("direct:consign", "{\"reference\":\"C2\",\"shipments\":[{\"id\":\"S2\",\"weight\":0}]}"));
        JsonSchemaValidationException validation = assertInstanceOf(JsonSchemaValidationException.class, e.getCause());
        assertEquals(Consignment.class, validation.getType());
        assertEquals(1, validation.getErrors().size(), validation.getErrors().toString());
        assertTrue(validation.getErrors().getFirst().contains("/shipments/0/weight"), validation.getErrors().toString());
    }

    @Test
    void resolvesTheSchemasAsResources() throws Exception {
        for (String name : List.of("Shipment", Shipment.class.getName(), "json-schema-validators-test-shipment")) {
            Resource resource = PluginHelper.getResourceLoader(camelContext).resolveResource("jsonschema:" + name);
            assertTrue(resource.exists(), name);
            try (InputStream in = resource.getInputStream()) {
                assertTrue(new String(in.readAllBytes(), StandardCharsets.UTF_8).contains("\"weight\""), name);
            }
        }
        // a titled type is found by the name of its schema, which comes from the title
        Resource consignment = PluginHelper.getResourceLoader(camelContext).resolveResource("jsonschema:consignment");
        try (InputStream in = consignment.getInputStream()) {
            // Micronaut JSON Schema references the schema of Shipment by its classpath: URI, and the resource
            // bundles it under $defs, so that any validator reads it without resolving the reference
            String schema = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(schema.contains("\"$defs\"") && schema.contains("\"weight\""), schema);
            assertFalse(schema.contains("\"$ref\":\"classpath:"), schema);
        }
        assertFalse(PluginHelper.getResourceLoader(camelContext).resolveResource("jsonschema:Unknown").exists());
    }

    @Test
    void rejectsAMissingBody() {
        Validator validator = camelContext.resolveValidator(new DataType(Shipment.class));
        Exchange exchange = new DefaultExchange(camelContext);

        ValidationException e = assertThrows(ValidationException.class, () -> validator.validate(exchange.getIn(), new DataType(Shipment.class)));

        assertTrue(e.getMessage().contains("No body to validate"), e.getMessage());
    }

    @Test
    void keepsAStreamCacheBodyReadable() throws Exception {
        String json = "{\"id\":\"S3\",\"weight\":4}";
        Validator validator = camelContext.resolveValidator(new DataType(Shipment.class));
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getIn().setBody(new InputStreamCache(json.getBytes(StandardCharsets.UTF_8)));

        validator.validate(exchange.getIn(), new DataType(Shipment.class));

        assertEquals(json, exchange.getIn().getBody(String.class));
    }

    @Test
    void replacesAStreamBodyWithItsJson() throws Exception {
        String json = "{\"id\":\"S4\",\"weight\":5}";
        Validator validator = camelContext.resolveValidator(new DataType(Shipment.class));
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getIn().setBody(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));

        validator.validate(exchange.getIn(), new DataType(Shipment.class));

        assertEquals(json, exchange.getIn().getBody(String.class));
    }

    @Test
    void validatesTheTypesItReferences() throws Exception {
        MockEndpoint parcels = camelContext.getEndpoint("mock:parcels", MockEndpoint.class);
        parcels.expectedMessageCount(1);

        producerTemplate.sendBody("direct:parcel", "{\"id\":\"P1\",\"to\":{\"city\":\"Paris\"}}");
        parcels.assertIsSatisfied();

        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody("direct:parcel", "{\"id\":\"P2\",\"to\":{\"city\":\"\"}}"));
        assertEquals(1, assertInstanceOf(JsonSchemaValidationException.class, e.getCause()).getErrors().size());
    }

    @JsonSchema
    @Serdeable
    public record Shipment(@NotBlank String id, @Positive int weight) {
    }

    @JsonSchema
    @Serdeable
    public record Parcel(@NotBlank String id, Destination to) {
    }

    @JsonSchema(title = "ParcelDestination")
    @Serdeable
    public record Destination(@NotBlank String city) {
    }

    @JsonSchema(title = "Consignment")
    @Serdeable
    public record Consignment(@NotBlank String reference, List<Shipment> shipments) {
    }

    @Singleton
    @Requires(property = "spec.name", value = "JsonSchemaValidatorsTest")
    static class ShipmentRoutes extends RouteBuilder {

        @Override
        public void configure() {
            from("direct:ship")
                .inputTypeWithValidate(Shipment.class)
                .to("mock:shipped");
            from("direct:parcel")
                .inputTypeWithValidate(Parcel.class)
                .to("mock:parcels");

            from("direct:consign")
                .inputTypeWithValidate(Consignment.class)
                .to("mock:consigned");
            from("direct:quote")
                .outputTypeWithValidate(Shipment.class)
                .process(exchange -> exchange.getMessage().setBody(
                    new Shipment("S2", exchange.getMessage().getHeader("weight", Integer.class))));
        }
    }
}
