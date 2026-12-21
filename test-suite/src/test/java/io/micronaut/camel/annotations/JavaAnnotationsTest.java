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
package io.micronaut.camel.annotations;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelContextAware;
import org.apache.camel.Converter;
import org.apache.camel.Endpoint;
import org.apache.camel.EndpointInject;
import org.apache.camel.ProducerTemplate;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Camel's bean annotations on Java beans: the values they inject stay out of Camel's registry, explicit setters are
 * injection points of their own, converter instances get the Camel context, and nested classes and classes with
 * underscores get generated classes of their own.
 */
@MicronautTest
@Property(name = "spec.name", value = "JavaAnnotationsTest")
class JavaAnnotationsTest {

    @Inject
    CamelContext camelContext;

    @Inject
    FieldAndSetter fieldAndSetter;

    @Inject
    Shop.Orders nested;

    @Inject
    Shop_Orders topLevel;

    @Test
    void theInjectedEndpointsAreNotInCamelsRegistry() {
        Map<String, Endpoint> endpoints = camelContext.getRegistry().findByTypeWithName(Endpoint.class);

        assertFalse(endpoints.values().stream().anyMatch(endpoint -> endpoint.getEndpointUri().startsWith("direct://field")),
            endpoints::toString);
    }

    @Test
    void aFieldAndASetterOfTheSamePropertyInjectTheirOwnEndpoints() {
        assertEquals("direct://field", fieldAndSetter.orders.getEndpointUri());
        assertEquals("direct://setter", fieldAndSetter.fromSetter.getDefaultEndpoint().getEndpointUri());
    }

    @Test
    void aConverterInstanceGetsTheCamelContext() {
        assertEquals(new Label("a@" + camelContext.getName()), camelContext.getTypeConverter().convertTo(Label.class, "a"));
    }

    @Test
    void aNestedClassAndAClassWithAnUnderscoreAreInjected() {
        assertEquals("direct://nested", nested.endpoint.getEndpointUri());
        assertEquals("direct://top-level", topLevel.endpoint.getEndpointUri());
    }

    @Singleton
    @Requires(property = "spec.name", value = "JavaAnnotationsTest")
    static class FieldAndSetter {

        @EndpointInject("direct:field")
        Endpoint orders;

        ProducerTemplate fromSetter;

        @EndpointInject("direct:setter")
        public void setOrders(ProducerTemplate template) {
            this.fromSetter = template;
        }
    }

    public record Label(String text) {
    }

    @Converter
    public static class ContextConverters implements CamelContextAware {

        private CamelContext context;

        @Converter
        public Label toLabel(String text) {
            return new Label(text + "@" + context.getName());
        }

        @Override
        public CamelContext getCamelContext() {
            return context;
        }

        @Override
        public void setCamelContext(CamelContext camelContext) {
            this.context = camelContext;
        }
    }
}

class Shop {

    @Singleton
    @Requires(property = "spec.name", value = "JavaAnnotationsTest")
    static class Orders {
        @EndpointInject("direct:nested")
        Endpoint endpoint;
    }
}

@Singleton
@Requires(property = "spec.name", value = "JavaAnnotationsTest")
class Shop_Orders {
    @EndpointInject("direct:top-level")
    Endpoint endpoint;
}
