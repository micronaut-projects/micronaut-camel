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
package io.micronaut.camel.json;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.Consumer;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.direct.DirectEndpoint;
import org.apache.camel.spi.RestConfiguration;
import org.apache.camel.spi.RestConsumerFactory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The REST DSL binds JSON with the {@code micronaut-json} data format when the configuration selects it.
 */
@MicronautTest
@Property(name = "spec.name", value = "RestBindingTest")
@Property(name = "camel.rest.component", value = "test-rest")
@Property(name = "camel.rest.binding-mode", value = "json")
@Property(name = "camel.rest.json-data-format", value = MicronautJsonDataFormat.NAME)
class RestBindingTest {

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    Orders orders;

    @Test
    void aListIsUnmarshalledToItsElementType() {
        producerTemplate.sendBodyAndHeader("direct:rest-post-orders", "[{\"item\":\"book\"},{\"item\":\"cup\"}]",
            Exchange.CONTENT_TYPE, "application/json");

        assertEquals(List.of(new Order("book"), new Order("cup")), orders.received);
    }

    @Test
    void anObjectIsUnmarshalledToItsTypeAndTheReplyIsMarshalled() {
        String reply = producerTemplate.requestBodyAndHeader("direct:rest-put-order", "{\"item\":\"lamp\"}",
            Exchange.CONTENT_TYPE, "application/json", String.class);

        assertEquals("{\"item\":\"LAMP\"}", reply);
    }

    @Serdeable
    public record Order(String item) {
    }

    @Singleton
    @Requires(property = "spec.name", value = "RestBindingTest")
    static class Orders {
        final List<Object> received = new CopyOnWriteArrayList<>();
    }

    /**
     * A REST component whose consumers are {@code direct:rest-<verb>-<path>} endpoints, so that the
     * test needs no HTTP server.
     */
    @Singleton
    @Named("test-rest")
    @Requires(property = "spec.name", value = "RestBindingTest")
    static class DirectRestConsumerFactory implements RestConsumerFactory {
        @Override
        public Consumer createConsumer(CamelContext camelContext, Processor processor, String verb, String basePath,
                                       String uriTemplate, String consumes, String produces, RestConfiguration configuration,
                                       Map<String, Object> parameters) throws Exception {
            String path = (basePath + (uriTemplate != null ? uriTemplate : "")).replaceAll("^/+", "").replace('/', '-');
            return camelContext.getEndpoint("direct:rest-" + verb + "-" + path, DirectEndpoint.class).createConsumer(processor);
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "RestBindingTest")
    static class Routes extends RouteBuilder {
        private final Orders orders;

        Routes(Orders orders) {
            this.orders = orders;
        }

        @Override
        public void configure() {
            rest("/orders").post().type(Order[].class).to("direct:orders");
            rest("/order").put().type(Order.class).outType(Order.class).to("direct:order");

            from("direct:orders").process(exchange -> orders.received.addAll(exchange.getMessage().getBody(List.class)));
            from("direct:order").process(exchange -> {
                Order order = exchange.getMessage().getBody(Order.class);
                exchange.getMessage().setBody(new Order(order.item().toUpperCase()));
            });
        }
    }
}
