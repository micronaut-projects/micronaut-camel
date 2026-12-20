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
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.jsonvalidator.JsonValidationException;
import org.apache.camel.component.mock.MockEndpoint;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The validators of the {@code @JsonSchema} types with {@code camel-json-validator}, without the Micronaut JSON
 * Schema validator.
 */
@MicronautTest
@Property(name = "spec.name", value = "JsonValidatorEndpointValidatorTest")
class JsonValidatorEndpointValidatorTest {

    private static final String VALID = "{\"id\":\"S1\",\"weight\":12,\"to\":{\"city\":\"Paris\"}}";

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Test
    void validatesTheInputAgainstTheSchemaOfItsType() throws Exception {
        MockEndpoint shipped = camelContext.getEndpoint("mock:shipped", MockEndpoint.class);
        shipped.expectedBodiesReceived(new Shipment("S1", 12, new Destination("Paris")));

        producerTemplate.sendBody("direct:ship", VALID);

        shipped.assertIsSatisfied();
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody("direct:ship", "{\"id\":\"\",\"weight\":-1,\"to\":{\"city\":\"\"}}"));
        JsonValidationException validation = assertInstanceOf(JsonValidationException.class, e.getCause());
        // the errors of the nested type too, whose schema is referenced by the schema of the shipment
        assertEquals(3, validation.getNumberOfErrors(), validation.getMessage());
    }

    @JsonSchema
    @Serdeable
    public record Shipment(@NotBlank String id, @Positive int weight, Destination to) {
    }

    @JsonSchema
    @Serdeable
    public record Destination(@NotBlank String city) {
    }

    @Singleton
    @Requires(property = "spec.name", value = "JsonValidatorEndpointValidatorTest")
    static class ShipmentRoutes extends RouteBuilder {

        @Override
        public void configure() {
            from("direct:ship")
                .inputTypeWithValidate(Shipment.class)
                .to("mock:shipped");
        }
    }
}
