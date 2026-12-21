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
package io.micronaut.camel.processor;

import io.micronaut.annotation.processing.test.JavaParser;
import org.junit.jupiter.api.Test;

import javax.tools.JavaFileObject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CamelAnnotationsVisitorTest {

    private static final String SERVICE = """
        package test;

        import jakarta.inject.Singleton;
        import org.apache.camel.BeanInject;
        import org.apache.camel.Consume;
        import org.apache.camel.Endpoint;
        import org.apache.camel.EndpointInject;
        import org.apache.camel.Produce;
        import org.apache.camel.ProducerTemplate;
        import org.apache.camel.PropertyInject;

        @Singleton
        class OrderService {

            @EndpointInject("direct:orders")
            Endpoint orders;

            @Produce("direct:audit")
            ProducerTemplate audit;

            @BeanInject("pricing")
            Object pricing;

            @PropertyInject(value = "shop.currency", defaultValue = "EUR")
            String currency;

            @Consume("direct:in")
            public void receive(String body) {
            }
        }
        """;

    @Test
    void generatesAFactoryForTheEndpointInjections() {
        Map<String, String> sources = generate("test.OrderService", SERVICE);

        String factory = sources.get("OrderServiceCamelInjections.java");
        assertTrue(factory.contains("@Factory"), factory);
        assertTrue(factory.contains("@CamelInject(\n      owner = \"test.OrderService\"\n  )"), factory);
        assertTrue(factory.contains("@Secondary"), factory);
        assertTrue(factory.contains("@CamelInternal"), factory);
        assertTrue(factory.contains("public Endpoint inject0(InjectionPoint<?> injectionPoint, CamelContext camelContext)"), factory);
        assertTrue(factory.contains("public ProducerTemplate inject1("), factory);
        assertTrue(factory.contains("CamelInjections.inject(org.apache.camel.Endpoint.class, injectionPoint, camelContext)"), factory);
    }

    @Test
    void generatesATypeConverterLoader() {
        Map<String, String> sources = generate("test.MoneyConverters", """
            package test;

            import org.apache.camel.Converter;
            import org.apache.camel.Exchange;

            @Converter
            public class MoneyConverters {

                @Converter
                public static Integer toCents(String value) {
                    return Integer.parseInt(value) * 100;
                }

                @Converter
                public String toText(byte[] value, Exchange exchange) {
                    return new String(value);
                }
            }
            """);

        String loader = sources.get("MoneyConvertersTypeConverterLoader.java");
        assertTrue(loader.contains("extends GeneratedTypeConverterLoader"), loader);
        assertTrue(loader.contains("@Singleton"), loader);
        assertTrue(loader.contains("@Bean(\n    typed = TypeConverterLoader.class\n)"), loader);
        assertTrue(loader.contains("@CamelInternal"), loader);
        assertTrue(loader.contains("this.addConverter(registry, java.lang.String.class, java.lang.Integer.class, false, 0);"), loader);
        assertTrue(loader.contains("this.addConverter(registry, byte[].class, java.lang.String.class, false, 1);"), loader);
        assertTrue(loader.contains("private final MoneyConverters converters = new test.MoneyConverters();"), loader);
        assertTrue(loader.contains("GeneratedTypeConverterLoader.initialize(this.converters, registry);"), loader);
        assertTrue(loader.contains("MoneyConverters.toCents((String) value)"), loader);
        assertTrue(loader.contains("this.converters.toText((byte[]) value, exchange)"), loader);
    }

    @Test
    void classesWithoutCamelInjectionsGetNoFactory() {
        Map<String, String> sources = generate("test.Plain", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Consume;

            @Singleton
            class Plain {
                @Consume("direct:in")
                public void receive(String body) {
                }
            }
            """);

        assertFalse(sources.keySet().stream().anyMatch(name -> name.contains("CamelInjections")), sources::toString);
    }

    @Test
    void factoryMethodsAreTypedSoThatSubtypesDoNotClash() {
        Map<String, String> sources = generate("test.Stock", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Endpoint;
            import org.apache.camel.EndpointInject;
            import org.apache.camel.support.DefaultEndpoint;

            @Singleton
            class Stock {

                @EndpointInject("mock:stock")
                Endpoint endpoint;

                @EndpointInject("mock:stock")
                DefaultEndpoint mock;
            }
            """);

        String factory = sources.get("StockCamelInjections.java");
        assertTrue(factory.contains("@Bean(\n      typed = Endpoint.class\n  )"), factory);
        assertTrue(factory.contains("@Bean(\n      typed = DefaultEndpoint.class\n  )"), factory);
    }

    @Test
    void factoryMethodsKeepTheTypeArgumentsOfProducedInterfaces() {
        Map<String, String> sources = generate("test.Senders", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Produce;

            @Singleton
            class Senders {

                interface Sender<T> {
                    void send(T value);
                }

                @Produce("direct:numbers")
                Sender<Integer> numbers;

                @Produce("direct:texts")
                Sender<String> texts;
            }
            """);

        String factory = sources.get("SendersCamelInjections.java");
        assertTrue(factory.contains("public Senders.Sender<Integer> inject0("), factory);
        assertTrue(factory.contains("public Senders.Sender<String> inject1("), factory);
        assertTrue(factory.contains("CamelInjections.inject(test.Senders.Sender.class, injectionPoint, camelContext)"), factory);
    }

    @Test
    void typeArgumentsThatDifferInArrayDimensionsGetTheirOwnFactoryMethods() {
        Map<String, String> sources = generate("test.BatchSenders", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Produce;

            @Singleton
            class BatchSenders {

                interface Sender<T> {
                    void send(T value);
                }

                @Produce("direct:text")
                Sender<String> text;

                @Produce("direct:texts")
                Sender<String[]> texts;
            }
            """);

        String factory = sources.get("BatchSendersCamelInjections.java");
        assertTrue(factory.contains("public BatchSenders.Sender<String> inject0("), factory);
        assertTrue(factory.contains("public BatchSenders.Sender<String[]> inject1("), factory);
    }

    @Test
    void factoryMethodsOfWildcardTypesReturnTheWildcards() {
        Map<String, String> sources = generate("test.AnySenders", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Produce;

            @Singleton
            class AnySenders {

                interface Sender<T> {
                    void send(T value);
                }

                @Produce("direct:any")
                Sender<?> any;
            }
            """);

        String factory = sources.get("AnySendersCamelInjections.java");
        assertTrue(factory.contains("public AnySenders.Sender<?> inject0("), factory);
    }

    @Test
    void privateInjectedTypesAreReported() {
        RuntimeException error = assertThrows(RuntimeException.class, () -> generate("test.Hidden", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Produce;

            @Singleton
            class Hidden {

                private interface Sender {
                    void send(String value);
                }

                @Produce("direct:hidden")
                Sender sender;
            }
            """));

        assertTrue(error.getMessage().contains("the type is not visible to the generated factory"), error::getMessage);
    }

    @Test
    void aConverterMustTakeTheExchangeItselfRatherThanASubtype() {
        // the generated call passes an Exchange, which a subtype parameter cannot take
        RuntimeException error = assertThrows(RuntimeException.class, () -> generate("test.ExchangeConverters", """
            package test;

            import org.apache.camel.Converter;
            import org.apache.camel.support.DefaultExchange;

            @Converter
            public class ExchangeConverters {

                @Converter
                public static Integer toCents(String value, DefaultExchange exchange) {
                    return Integer.valueOf(value);
                }
            }
            """));

        assertTrue(error.getMessage().contains("A @Converter method must be public, return a value, and take the value to convert "
            + "and optionally the Exchange"), error::getMessage);
        assertTrue(error.getMessage().contains("toCents"), error::getMessage);
    }

    @Test
    void aConverterMustTakeASingleExchangeRatherThanAnArray() {
        // the generated call passes one Exchange, which an array parameter cannot take
        RuntimeException error = assertThrows(RuntimeException.class, () -> generate("test.ExchangesConverters", """
            package test;

            import org.apache.camel.Converter;
            import org.apache.camel.Exchange;

            @Converter
            public class ExchangesConverters {

                @Converter
                public static Integer toPence(String value, Exchange[] exchanges) {
                    return Integer.valueOf(value);
                }
            }
            """));

        assertTrue(error.getMessage().contains("A @Converter method must be public, return a value, and take the value to convert "
            + "and optionally the Exchange"), error::getMessage);
        assertTrue(error.getMessage().contains("toPence"), error::getMessage);
    }

    @Test
    void convertersHonourAllowNullPrimitivesAndArrayDimensions() {
        Map<String, String> sources = generate("test.MyCamelInjectionsConverters", """
            package test;

            import org.apache.camel.Converter;

            @Converter
            public class MyCamelInjectionsConverters {

                @Converter(allowNull = true)
                public static String toText(Integer value) {
                    return null;
                }

                @Converter
                public static int toInt(String value) {
                    return 1;
                }

                @Converter
                public static String fromRows(byte[][] value) {
                    return "";
                }
            }
            """);

        // named after the class only, even when its name contains CamelInjections
        String loader = sources.get("MyCamelInjectionsConvertersTypeConverterLoader.java");
        assertTrue(loader.contains("this.addConverter(registry, java.lang.Integer.class, java.lang.String.class, true, 0);"), loader);
        assertTrue(loader.contains("this.addConverter(registry, java.lang.String.class, java.lang.Integer.class, false, 1);"), loader);
        assertTrue(loader.contains("this.addConverter(registry, GeneratedTypeConverterLoader.arrayType(byte.class, 2), java.lang.String.class, false, 2);"), loader);
        assertTrue(loader.contains("MyCamelInjectionsConverters.fromRows((byte[][]) value)"), loader);
        assertFalse(loader.contains("private final"), loader);
    }

    @Test
    void theConverterBeanIsInjectedIntoTheLoader() {
        Map<String, String> sources = generate("test.PriceConverters", """
            package test;

            import io.micronaut.context.annotation.Value;
            import jakarta.inject.Singleton;
            import org.apache.camel.Converter;

            @Singleton
            @Converter
            public class PriceConverters {

                private final String currency;

                PriceConverters(@Value("${shop.currency}") String currency) {
                    this.currency = currency;
                }

                @Converter
                public String toPrice(Integer amount) {
                    return amount + " " + currency;
                }
            }
            """);

        String loader = sources.get("PriceConvertersTypeConverterLoader.java");
        assertTrue(loader.contains("public PriceConvertersTypeConverterLoader(PriceConverters converters)"), loader);
        assertTrue(loader.contains("beans = PriceConverters.class"), loader);
        assertFalse(loader.contains("new PriceConverters()"), loader);
        assertTrue(loader.contains("this.converters.toPrice((Integer) value)"), loader);
    }

    @Test
    void recordComponentsAreInjectedWithTheConstructor() {
        Map<String, String> sources = generate("test.Settings", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.BeanInject;
            import org.apache.camel.PropertyInject;

            @Singleton
            record Settings(@BeanInject("warehouse") Object warehouse, @PropertyInject("shop.currency") String currency) {
            }
            """);

        assertTrue(sources.isEmpty(), sources::toString);
    }

    @Test
    void propertyPlaceholdersHoldOnlyTheDefaultValuesTheyCanExpress() {
        assertEquals("${shop.currency}", CamelAnnotationsVisitor.propertyPlaceholder("shop.currency", ""));
        assertEquals("${shop.currency:EUR}", CamelAnnotationsVisitor.propertyPlaceholder("shop.currency", "EUR"));
        assertEquals("${shop.url:http://localhost}", CamelAnnotationsVisitor.propertyPlaceholder("shop.url", "http://localhost"));
        assertNull(CamelAnnotationsVisitor.propertyPlaceholder("shop.region", "a}b:c"));
        assertNull(CamelAnnotationsVisitor.propertyPlaceholder("shop.region", "${other}"));
    }

    @Test
    void nestedClassesAndClassesWithUnderscoresGetDistinctNames() {
        Map<String, String> sources = generate("test.Shop", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Endpoint;
            import org.apache.camel.EndpointInject;

            class Shop {

                @Singleton
                static class Orders {
                    @EndpointInject("direct:nested")
                    Endpoint endpoint;
                }
            }

            @Singleton
            class Shop_Orders {
                @EndpointInject("direct:top-level")
                Endpoint endpoint;
            }
            """);

        assertTrue(sources.containsKey("Shop_0OrdersCamelInjections.java"), sources.keySet()::toString);
        assertTrue(sources.containsKey("Shop_1OrdersCamelInjections.java"), sources.keySet()::toString);
        assertTrue(sources.get("Shop_0OrdersCamelInjections.java").contains("owner = \"test.Shop$Orders\""), sources.keySet()::toString);
    }

    @Test
    void anExplicitJavaSetterIsAnInjectionPointOfItsOwn() {
        Map<String, String> sources = generate("test.Orders", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Endpoint;
            import org.apache.camel.EndpointInject;
            import org.apache.camel.ProducerTemplate;

            @Singleton
            class Orders {

                @EndpointInject("direct:a")
                Endpoint orders;

                @EndpointInject("direct:b")
                public void setOrders(ProducerTemplate template) {
                }
            }
            """);

        String factory = sources.get("OrdersCamelInjections.java");
        assertTrue(factory.contains("public Endpoint inject0("), factory);
        assertTrue(factory.contains("public ProducerTemplate inject1("), factory);
    }

    private static Map<String, String> generate(String className, String source) {
        try (JavaParser parser = new JavaParser()) {
            Iterable<? extends JavaFileObject> generated = parser.generate(className, source);
            return StreamSupport.stream(generated.spliterator(), false)
                .filter(file -> file.getName().endsWith(".java"))
                .collect(Collectors.toMap(
                    file -> file.getName().substring(file.getName().lastIndexOf('/') + 1),
                    CamelAnnotationsVisitorTest::read));
        }
    }

    private static String read(JavaFileObject file) {
        try {
            return file.getCharContent(true).toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
