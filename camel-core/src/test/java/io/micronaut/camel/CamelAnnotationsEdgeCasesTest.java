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
package io.micronaut.camel;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.BeanInject;
import org.apache.camel.CamelContext;
import org.apache.camel.Consume;
import org.apache.camel.Converter;
import org.apache.camel.Endpoint;
import org.apache.camel.EndpointInject;
import org.apache.camel.Produce;
import org.apache.camel.PropertyInject;
import org.apache.camel.TypeConverter;
import org.apache.camel.support.DefaultEndpoint;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Regression tests of the code that the annotation processor generates for Camel's annotations.
 */
@MicronautTest
@Property(name = "spec.name", value = "CamelAnnotationsEdgeCasesTest")
@Property(name = "shop.currency", value = "EUR")
class CamelAnnotationsEdgeCasesTest {

    @Inject
    CamelContext camelContext;

    @Inject
    TypeConverter typeConverter;

    @Inject
    Endpoints endpoints;

    @Inject
    Settings settings;

    @Inject
    Inventory inventory;

    @Inject
    Senders senders;

    @Test
    void anEndpointAndAnEndpointSubtypeCanBeInjectedIntoOneBean() {
        assertEquals("mock://stock", endpoints.endpoint.getEndpointUri());
        assertSame(camelContext.getEndpoint("mock:stock"), endpoints.subtype);
    }

    @Test
    void theTypeConverterIsUniqueWhenThereAreConverterClasses() {
        assertSame(camelContext.getTypeConverter(), typeConverter);
    }

    @Test
    void convertersCanConvertToNullWhenTheyAllowIt() throws Exception {
        assertNull(camelContext.getTypeConverter().mandatoryConvertTo(Coupon.class, "none"));
        assertEquals(new Coupon("SAVE"), camelContext.getTypeConverter().convertTo(Coupon.class, "SAVE"));
    }

    @Test
    void convertersToPrimitiveTypesAreFoundByTheWrapperAndPrimitiveTypes() {
        assertEquals(5, camelContext.getTypeConverter().convertTo(Integer.class, new Weight(5)));
        assertEquals(5, camelContext.getTypeConverter().convertTo(int.class, new Weight(5)));
        assertEquals(new Weight(7), camelContext.getTypeConverter().convertTo(Weight.class, 7));
    }

    @Test
    void convertersOfMultiDimensionalArraysAreRegistered() {
        byte[][] rows = {"a".getBytes(StandardCharsets.UTF_8), "b".getBytes(StandardCharsets.UTF_8)};
        assertEquals("a,b", camelContext.getTypeConverter().convertTo(String.class, rows));
    }

    @Test
    void theConvertersOfABeanAreCalledOnTheBean() {
        assertEquals(new Price(3, "EUR"), camelContext.getTypeConverter().convertTo(Price.class, "3"));
    }

    @Test
    void theOverloadForTheMostSpecificSourceTypeIsUsed() {
        assertEquals(new Label("string:x"), camelContext.getTypeConverter().convertTo(Label.class, "x"));
        assertEquals(new Label("chars:x"), camelContext.getTypeConverter().convertTo(Label.class, new StringBuilder("x")));
    }

    @Test
    void recordComponentsAreInjected() {
        assertSame(camelContext.getRegistry().lookupByName("warehouse"), settings.warehouse());
        assertEquals("EUR", settings.currency());
        assertEquals("a}b:c", settings.region());
    }

    @Test
    void consumeMethodsNamedLikeAccessorsOfInjectedFieldsAreSubscribed() {
        camelContext.createProducerTemplate().sendBody("direct:inventory", "apple");

        assertEquals("apple", inventory.received);
        assertEquals("direct://inventory", inventory.value.getEndpointUri());
    }

    @Test
    void producedGenericInterfacesKeepTheirTypeArguments() {
        assertEquals("sent 1", senders.numbers.send(1));
        assertEquals("sent text", senders.texts.send("text"));
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelAnnotationsEdgeCasesTest")
    static class Endpoints {

        @EndpointInject("mock:stock")
        Endpoint endpoint;

        // not MockEndpoint: Micronaut Test resolves the type of the MockEndpoint field of CamelAnnotationsTest
        // without its qualifier, so another bean of that type in this compilation makes it ambiguous
        @EndpointInject("mock:stock")
        DefaultEndpoint subtype;
    }

    @Singleton
    @Named("warehouse")
    @Requires(property = "spec.name", value = "CamelAnnotationsEdgeCasesTest")
    static class Warehouse {
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelAnnotationsEdgeCasesTest")
    record Settings(
        @BeanInject("warehouse") Object warehouse,
        @PropertyInject("shop.currency") String currency,
        @PropertyInject(value = "shop.region", defaultValue = "a}b:c") String region) {
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelAnnotationsEdgeCasesTest")
    static class Inventory {

        @EndpointInject("direct:inventory")
        Endpoint value;

        volatile String received;

        @Consume("direct:inventory")
        public void setValue(String body) {
            received = body;
        }
    }

    public interface Sender<T> {
        String send(T value);
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelAnnotationsEdgeCasesTest")
    static class Senders {

        @Produce("direct:numbers")
        Sender<Integer> numbers;

        @Produce("direct:texts")
        Sender<String> texts;
    }

    @Singleton
    @Requires(property = "spec.name", value = "CamelAnnotationsEdgeCasesTest")
    static class SenderConsumers {

        @Consume("direct:numbers")
        public String number(Integer value) {
            return "sent " + value;
        }

        @Consume("direct:texts")
        public String text(String value) {
            return "sent " + value;
        }
    }

    public record Coupon(String code) {
    }

    public record Weight(int grams) {
    }

    public record Price(int amount, String currency) {
    }

    public record Label(String text) {
    }

    @Converter
    public static class EdgeCaseConverters {

        @Converter(allowNull = true)
        public static Coupon toCoupon(String code) {
            return "none".equals(code) ? null : new Coupon(code);
        }

        @Converter
        public static int toGrams(Weight weight) {
            return weight.grams();
        }

        @Converter
        public static Weight toWeight(int grams) {
            return new Weight(grams);
        }

        @Converter
        public static String fromRows(byte[][] rows) {
            StringBuilder text = new StringBuilder();
            for (byte[] row : rows) {
                text.append(text.isEmpty() ? "" : ",").append(new String(row, StandardCharsets.UTF_8));
            }
            return text.toString();
        }

        @Converter
        public static Label fromChars(CharSequence chars) {
            return new Label("chars:" + chars);
        }

        @Converter
        public static Label fromString(String text) {
            return new Label("string:" + text);
        }
    }

    @Singleton
    @Converter
    @Requires(property = "spec.name", value = "CamelAnnotationsEdgeCasesTest")
    public static class PriceConverters {

        private final String currency;

        PriceConverters(@Value("${shop.currency}") String currency) {
            this.currency = currency;
        }

        @Converter
        public Price toPrice(String amount) {
            return new Price(Integer.parseInt(amount), currency);
        }
    }
}
