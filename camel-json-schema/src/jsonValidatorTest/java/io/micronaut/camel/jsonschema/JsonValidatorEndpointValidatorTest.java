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
import org.apache.camel.component.jsonvalidator.JsonValidationException;
import org.apache.camel.component.mock.MockEndpoint;
import org.apache.camel.converter.stream.InputStreamCache;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.spi.DataType;
import org.apache.camel.spi.Validator;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Inject
    JsonSchemaValidators validators;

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

    @Test
    void rejectsAMissingBody() {
        Validator validator = camelContext.resolveValidator(new DataType(Shipment.class));
        Exchange exchange = new DefaultExchange(camelContext);

        ValidationException e = assertThrows(ValidationException.class, () -> validator.validate(exchange.getIn(), new DataType(Shipment.class)));

        assertTrue(e.getMessage().contains("No body to validate"), e.getMessage());
    }

    @Test
    void keepsAStreamCacheBodyReadable() throws Exception {
        Validator validator = camelContext.resolveValidator(new DataType(Shipment.class));
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getIn().setBody(new InputStreamCache(VALID.getBytes(StandardCharsets.UTF_8)));

        validator.validate(exchange.getIn(), new DataType(Shipment.class));

        assertEquals(VALID, exchange.getIn().getBody(String.class));
    }

    @Test
    void stopsWithoutLeavingAProducer() throws Exception {
        Validator validator = camelContext.resolveValidator(new DataType(Shipment.class));
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getIn().setBody(VALID);
        validator.validate(exchange.getIn(), new DataType(Shipment.class));

        validator.stop();
        validator.start();

        exchange.getIn().setBody("{\"id\":\"S1\"}");
        assertThrows(ValidationException.class, () -> validator.validate(exchange.getIn(), new DataType(Shipment.class)));
    }

    @Test
    void startsNoProducerOnceTheContextStops() throws Exception {
        DataType type = new DataType(Shipment.class);
        // a context of its own to stop, with the beans of the application
        try (CamelContext context = new DefaultCamelContext(camelContext.getRegistry())) {
            validators.configure(context);
            context.start();
            Validator validator = context.resolveValidator(type);
            Exchange exchange = new DefaultExchange(context);
            // the context stops while a validation reads the body
            exchange.getIn().setBody(new ByteArrayInputStream(VALID.getBytes(StandardCharsets.UTF_8)) {
                @Override
                public synchronized int read(byte[] bytes, int offset, int length) {
                    context.stop();
                    return super.read(bytes, offset, length);
                }
            });

            ValidationException e = assertThrows(ValidationException.class, () -> validator.validate(exchange.getIn(), type));
            assertInstanceOf(IllegalStateException.class, e.getCause());

            context.start();
            Validator restarted = context.resolveValidator(type);
            exchange.getIn().setBody(VALID);
            restarted.validate(exchange.getIn(), type);
            exchange.getIn().setBody("{\"id\":\"S1\"}");
            assertThrows(ValidationException.class, () -> restarted.validate(exchange.getIn(), type));
        }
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
