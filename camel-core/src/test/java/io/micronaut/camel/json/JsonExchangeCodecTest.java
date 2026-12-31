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

import io.micronaut.core.annotation.Introspected;
import io.micronaut.json.JsonMapper;
import io.micronaut.context.annotation.Property;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePattern;
import org.apache.camel.ExchangePropertyKey;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest(startApplication = false)
@Property(name = "spec.name", value = "JsonExchangeCodecTest")
class JsonExchangeCodecTest {

    @Inject
    CamelContext camelContext;

    @Inject
    JsonExchangeCodec codec;

    @Inject
    JsonMapper jsonMapper;

    @Test
    void storesTheBodyAndTheHeadersWithTheirTypes() throws IOException {
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody(new Order("book", 2));
        UUID id = UUID.randomUUID();
        Instant now = Instant.parse("2026-10-10T10:15:30Z");
        exchange.getMessage().setHeader("id", id);
        exchange.getMessage().setHeader("count", 3);
        exchange.getMessage().setHeader("total", 3L);
        exchange.getMessage().setHeader("price", new BigDecimal("12.50"));
        exchange.getMessage().setHeader("at", now);
        exchange.getMessage().setHeader("date", new Date(now.toEpochMilli()));
        exchange.getMessage().setHeader("bytes", "abc".getBytes(StandardCharsets.UTF_8));
        exchange.getMessage().setHeader("tags", List.of("a", "b"));
        exchange.getMessage().setHeader("sorted", new TreeMap<>(Map.of("b", 2, "a", 1)));
        exchange.getMessage().setHeader("order", new Order("pen", 1));
        exchange.getMessage().setHeader("thread", Thread.currentThread());
        exchange.setProperty(Exchange.AGGREGATED_SIZE, 2);
        exchange.setProperty(Exchange.AGGREGATED_CORRELATION_KEY, "books");
        exchange.setProperty("other", "not stored");

        Exchange restored = codec.decode(camelContext, codec.encode(exchange, true));

        assertEquals(exchange.getExchangeId(), restored.getExchangeId());
        assertEquals(new Order("book", 2), restored.getMessage().getBody());
        assertEquals(id, restored.getMessage().getHeader("id"));
        assertEquals(3, restored.getMessage().getHeader("count"));
        assertEquals(3L, restored.getMessage().getHeader("total"));
        assertEquals(new BigDecimal("12.50"), restored.getMessage().getHeader("price"));
        assertEquals(now, restored.getMessage().getHeader("at"));
        assertEquals(new Date(now.toEpochMilli()), restored.getMessage().getHeader("date"));
        assertArrayEquals("abc".getBytes(StandardCharsets.UTF_8), restored.getMessage().getHeader("bytes", byte[].class));
        assertEquals(List.of("a", "b"), restored.getMessage().getHeader("tags"));
        assertInstanceOf(TreeMap.class, restored.getMessage().getHeader("sorted"));
        assertEquals(Map.of("a", 1, "b", 2), restored.getMessage().getHeader("sorted"));
        assertEquals(new Order("pen", 1), restored.getMessage().getHeader("order"));
        assertFalse(restored.getMessage().hasHeaders() && restored.getMessage().getHeaders().containsKey("thread"));
        assertEquals(2, restored.getProperty(Exchange.AGGREGATED_SIZE));
        assertEquals("books", restored.getProperty(Exchange.AGGREGATED_CORRELATION_KEY));
        assertNull(restored.getProperty("other"));
    }

    @Test
    void storesOnlyTheHeadersOfJdkValueTypesByDefault() throws IOException {
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody("hello");
        exchange.getMessage().setHeader("name", "Fred");
        exchange.getMessage().setHeader("order", new Order("pen", 1));

        Exchange restored = codec.decode(camelContext, codec.encode(exchange, false));

        assertEquals("hello", restored.getMessage().getBody());
        assertEquals("Fred", restored.getMessage().getHeader("name"));
        assertNull(restored.getMessage().getHeader("order"));
    }

    @Test
    void storesCollectionsOfIntrospectedTypes() throws IOException {
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody(new ArrayList<>(List.of(new Order("book", 1), new Order("pen", 2))));

        Exchange restored = codec.decode(camelContext, codec.encode(exchange, false));

        assertEquals(List.of(new Order("book", 1), new Order("pen", 2)), restored.getMessage().getBody());

        exchange.getMessage().setBody(new LinkedHashSet<>(List.of("a", "b")));
        Object set = codec.decode(camelContext, codec.encode(exchange, false)).getMessage().getBody();
        assertInstanceOf(Set.class, set);
        assertEquals(Set.of("a", "b"), set);
    }

    @Test
    void failsForABodyThatCannotBeStored() {
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody(new Object());

        assertThrows(IOException.class, () -> codec.encode(exchange, false));
    }

    @Test
    void storesTheGroupedExchangesOfListAggregationStrategies() throws IOException {
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody(new Order("book", 1));
        Exchange first = new DefaultExchange(camelContext);
        first.getMessage().setBody(new Order("book", 1));
        first.getMessage().setHeader("basket", "a");
        Exchange second = new DefaultExchange(camelContext);
        second.getMessage().setBody("pen");
        exchange.setProperty(ExchangePropertyKey.GROUPED_EXCHANGE, new ArrayList<>(List.of(first, second)));

        Exchange restored = codec.decode(camelContext, codec.encode(exchange, false));

        List<?> grouped = restored.getProperty(ExchangePropertyKey.GROUPED_EXCHANGE, List.class);
        assertEquals(2, grouped.size());
        Exchange restoredFirst = assertInstanceOf(Exchange.class, grouped.get(0));
        assertEquals(first.getExchangeId(), restoredFirst.getExchangeId());
        assertEquals(new Order("book", 1), restoredFirst.getMessage().getBody());
        assertEquals("a", restoredFirst.getMessage().getHeader("basket"));
        assertEquals("pen", assertInstanceOf(Exchange.class, grouped.get(1)).getMessage().getBody());

        exchange.setProperty(ExchangePropertyKey.GROUPED_EXCHANGE, new ArrayList<>(List.of(new Order("pen", 2), "cup")));
        restored = codec.decode(camelContext, codec.encode(exchange, false));
        assertEquals(List.of(new Order("pen", 2), "cup"), restored.getProperty(ExchangePropertyKey.GROUPED_EXCHANGE, List.class));
    }

    @Test
    void storesOnlyTheHeadersAndVariablesOfGroupedExchangesThatAreReadBack() throws IOException {
        // a grouped exchange is two levels deep: its values have two levels less than those of the aggregate
        JsonExchangeCodec bounded = new JsonExchangeCodec(jsonMapper, List.of(), JsonExchangeCodec.DEFAULT_MAX_SIZE, 4);
        Exchange first = new DefaultExchange(camelContext);
        first.getMessage().setBody("book");
        first.getMessage().setHeader("fits", List.of("a"));
        first.getMessage().setHeader("tooDeep", List.of(List.of("a")));
        first.setVariable("fits", List.of("b"));
        first.setVariable("tooDeep", List.of(List.of("b")));
        Exchange aggregated = new DefaultExchange(camelContext);
        aggregated.setProperty(ExchangePropertyKey.GROUPED_EXCHANGE, List.of(first));

        Exchange restored = bounded.decode(camelContext, bounded.encode(aggregated, true));

        Exchange restoredFirst = assertInstanceOf(Exchange.class, restored.getProperty(ExchangePropertyKey.GROUPED_EXCHANGE, List.class).get(0));
        assertEquals(Map.of("fits", List.of("a")), restoredFirst.getMessage().getHeaders());
        assertEquals(Map.of("fits", List.of("b")), restoredFirst.getVariables());
    }

    @Test
    void storesNoGroupedExchangeThatIsTooDeepToBeReadBack() throws IOException {
        // an empty exchange has no values of its own that are too deep, but it is a value of the list itself
        Exchange aggregated = new DefaultExchange(camelContext);
        aggregated.setProperty(ExchangePropertyKey.GROUPED_EXCHANGE, List.of(new DefaultExchange(camelContext)));
        JsonExchangeCodec one = new JsonExchangeCodec(jsonMapper, List.of(), JsonExchangeCodec.DEFAULT_MAX_SIZE, 1);
        JsonExchangeCodec two = new JsonExchangeCodec(jsonMapper, List.of(), JsonExchangeCodec.DEFAULT_MAX_SIZE, 2);

        assertThrows(IOException.class, () -> one.encode(aggregated, true));

        Exchange restored = two.decode(camelContext, two.encode(aggregated, true));
        assertInstanceOf(Exchange.class, restored.getProperty(ExchangePropertyKey.GROUPED_EXCHANGE, List.class).get(0));
    }

    @Test
    void failsForGroupedBodiesThatCannotBeStored() {
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody("book");
        exchange.setProperty(ExchangePropertyKey.GROUPED_EXCHANGE, new ArrayList<>(List.of("book", new Object())));

        assertThrows(IOException.class, () -> codec.encode(exchange, false));
    }

    @Test
    void storesNoSubclassOfAJdkValueTypeThatIsNotAllowed() throws IOException {
        // stored with their type, which the codec does not read back
        for (Object value : List.of(new Amount("1.50"), new Count("2"), new Moment(1000L))) {
            Exchange body = new DefaultExchange(camelContext);
            body.getMessage().setBody(value);
            assertThrows(IOException.class, () -> codec.encode(body, false), () -> value.getClass().getName());

            Exchange header = new DefaultExchange(camelContext);
            header.getMessage().setHeader("value", value);
            header.getMessage().setHeader("kept", new BigDecimal("1.50"));
            assertEquals(Map.of("kept", new BigDecimal("1.50")), codec.decode(camelContext, codec.encode(header, true)).getMessage().getHeaders());
        }
    }

    private static final class Amount extends BigDecimal {
        Amount(String value) {
            super(value);
        }
    }

    private static final class Count extends BigInteger {
        Count(String value) {
            super(value);
        }
    }

    private static final class Moment extends Timestamp {
        Moment(long time) {
            super(time);
        }
    }

    @Test
    void readsOnlyAllowedTypes() {
        byte[] json = """
            {"exchangeId":"1","body":{"type":"java.lang.ProcessBuilder","value":{}}}
            """.getBytes(StandardCharsets.UTF_8);

        IOException e = assertThrows(IOException.class, () -> codec.decode(camelContext, json));
        assertTrue(e.getMessage().contains("java.lang.ProcessBuilder"));
    }

    @Test
    void readsNoIntrospectedTypeThatIsNotDeserializable() {
        byte[] json = ("{\"exchangeId\":\"1\",\"body\":{\"type\":\"" + Settings.class.getName() + "\",\"value\":{\"secret\":\"x\"}}}")
            .getBytes(StandardCharsets.UTF_8);

        IOException e = assertThrows(IOException.class, () -> codec.decode(camelContext, json));
        assertTrue(e.getMessage().contains(Settings.class.getName()), e.getMessage());

        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody(new Settings("x"));
        assertThrows(IOException.class, () -> codec.encode(exchange, true), "a type that cannot be read back is not written");
    }

    @Test
    void unknownTypeNamesAreNotRemembered() throws IOException {
        int indexed = codec.typeIndex().size();
        Map<String, Class<?>> index = codec.typeIndex();
        for (int i = 0; i < 1000; i++) {
            byte[] json = ("{\"exchangeId\":\"1\",\"body\":{\"type\":\"com.example.Unknown" + i + "\",\"value\":{}}}")
                .getBytes(StandardCharsets.UTF_8);
            assertThrows(IOException.class, () -> codec.decode(camelContext, json));
        }

        assertSame(index, codec.typeIndex());
        assertEquals(indexed, codec.typeIndex().size());
        assertTrue(index.containsKey(Order.class.getName()), "the @Serdeable types are indexed");
        assertFalse(index.containsKey(Settings.class.getName()));
    }

    @Test
    void readsTheAllowedTypes() throws IOException {
        JsonExchangeCodec allowing = new JsonExchangeCodec(jsonMapper, List.of(URI.class), JsonExchangeCodec.DEFAULT_MAX_SIZE, JsonExchangeCodec.DEFAULT_MAX_DEPTH);
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody(URI.create("https://example.com/orders"));

        assertThrows(IOException.class, () -> codec.encode(exchange, true));
        assertEquals(URI.create("https://example.com/orders"), allowing.decode(camelContext, allowing.encode(exchange, true)).getMessage().getBody());
    }

    @Test
    void boundsTheSizeAndTheDepthOfWhatIsRead() throws IOException {
        JsonExchangeCodec bounded = new JsonExchangeCodec(jsonMapper, List.of(), 100, 4);
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody("x".repeat(200));
        byte[] large = codec.encode(exchange, false);

        assertThrows(IOException.class, () -> bounded.decode(camelContext, large));
        assertThrows(IOException.class, () -> bounded.decode(camelContext, new String(large, StandardCharsets.UTF_8)));
        assertThrows(IOException.class, () -> bounded.decode(camelContext, new ByteArrayInputStream(large)));

        String nested = "{\"type\":\"java.lang.String\",\"value\":\"a\"}";
        for (int i = 0; i < 10; i++) {
            nested = "{\"type\":\"java.util.ArrayList\",\"items\":[" + nested + "]}";
        }
        byte[] deep = ("{\"exchangeId\":\"1\",\"body\":" + nested + "}").getBytes(StandardCharsets.UTF_8);
        JsonExchangeCodec shallow = new JsonExchangeCodec(jsonMapper, List.of(), JsonExchangeCodec.DEFAULT_MAX_SIZE, 4);
        assertThrows(IOException.class, () -> shallow.decode(camelContext, deep));
        assertTrue(codec.decode(camelContext, deep).getMessage().getBody() instanceof List<?>);

        exchange.getMessage().setBody(List.of(List.of(List.of(List.of(List.of("a"))))));
        assertThrows(IOException.class, () -> shallow.encode(exchange, false));
    }

    @Test
    void boundsTheSizeOfWhatIsWritten() throws IOException {
        // an exchange that could not be read back is not stored
        JsonExchangeCodec bounded = new JsonExchangeCodec(jsonMapper, List.of(), 100, 4);
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody("x".repeat(200));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        assertThrows(IOException.class, () -> bounded.encode(exchange, false));
        assertThrows(IOException.class, () -> bounded.encodeToString(exchange, false));
        assertThrows(IOException.class, () -> bounded.encode(exchange, false, out));
        assertEquals(0, out.size(), "nothing is written");
    }

    @Test
    void measuresTheSizeInUtf8() throws IOException {
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody("\u00e9\u20ac\uD83D\uDE00".repeat(20));
        byte[] bytes = codec.encode(exchange, false);
        String json = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(json.length() < bytes.length);
        JsonExchangeCodec exact = new JsonExchangeCodec(jsonMapper, List.of(), bytes.length, 4);
        JsonExchangeCodec smaller = new JsonExchangeCodec(jsonMapper, List.of(), bytes.length - 1, 4);

        assertEquals(exchange.getMessage().getBody(), exact.decode(camelContext, bytes).getMessage().getBody());
        assertEquals(exchange.getMessage().getBody(), exact.decode(camelContext, json).getMessage().getBody());
        assertEquals(exchange.getMessage().getBody(), exact.decode(camelContext, new ByteArrayInputStream(bytes)).getMessage().getBody());
        assertEquals(json, exact.encodeToString(exchange, false));
        assertThrows(IOException.class, () -> smaller.decode(camelContext, bytes));
        assertThrows(IOException.class, () -> smaller.decode(camelContext, json));
        assertThrows(IOException.class, () -> smaller.decode(camelContext, new ByteArrayInputStream(bytes)));
        assertThrows(IOException.class, () -> smaller.encodeToString(exchange, false));
    }

    @Test
    void readsBackOnlyTheAggregationProperties() throws IOException {
        String json = "{\"exchangeId\":\"1\",\"body\":{\"type\":\"java.lang.String\",\"value\":\"a\"},\"properties\":{"
            + "\"" + Exchange.AGGREGATED_SIZE + "\":{\"type\":\"java.lang.Integer\",\"value\":2},"
            + "\"other\":{\"type\":\"java.lang.String\",\"value\":\"x\"}}}";

        Exchange restored = codec.decode(camelContext, json);

        assertEquals(2, restored.getProperty(Exchange.AGGREGATED_SIZE));
        assertNull(restored.getProperty("other"));
    }

    @Test
    void storesThePatternTheVariablesAndTheCorrelationKey() throws IOException {
        Exchange exchange = new DefaultExchange(camelContext, ExchangePattern.InOut);
        exchange.getMessage().setBody("hello");
        exchange.setVariable("customer", "Fred");
        exchange.setVariable("order", new Order("pen", 1));
        exchange.setProperty(Exchange.AGGREGATED_CORRELATION_KEY, new Order("basket", 1));

        Exchange restored = codec.decode(camelContext, codec.encodeToString(exchange, true));

        assertEquals(ExchangePattern.InOut, restored.getPattern());
        assertEquals("Fred", restored.getVariable("customer"));
        assertEquals(new Order("pen", 1), restored.getVariable("order"));
        assertEquals(new Order("basket", 1), restored.getProperty(Exchange.AGGREGATED_CORRELATION_KEY));

        Exchange restoredValuesOnly = codec.decode(camelContext, codec.encode(exchange, false));
        assertEquals("Fred", restoredValuesOnly.getVariable("customer"));
        assertNull(restoredValuesOnly.getVariable("order"));
    }

    @Test
    void storesTimestampsAndSortedCollections() throws IOException {
        Timestamp timestamp = Timestamp.from(Instant.parse("2026-10-10T10:15:30.123456789Z"));
        TreeMap<String, Integer> reversed = new TreeMap<>(Comparator.reverseOrder());
        reversed.putAll(Map.of("a", 1, "b", 2, "c", 3));
        TreeSet<String> reversedSet = new TreeSet<>(Comparator.reverseOrder());
        reversedSet.addAll(List.of("a", "b", "c"));
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody(timestamp);
        exchange.getMessage().setHeader("reversed", reversed);
        exchange.getMessage().setHeader("reversedSet", reversedSet);
        exchange.getMessage().setHeader("natural", new TreeSet<>(List.of("b", "a")));

        Exchange restored = codec.decode(camelContext, codec.encode(exchange, false));

        assertEquals(timestamp, restored.getMessage().getBody());
        assertEquals(List.of("c", "b", "a"), List.copyOf(restored.getMessage().getHeader("reversed", Map.class).keySet()));
        assertEquals(List.of("c", "b", "a"), List.copyOf(restored.getMessage().getHeader("reversedSet", Set.class)));
        assertInstanceOf(TreeSet.class, restored.getMessage().getHeader("natural"));
    }

    @Serdeable
    public record Order(String item, int quantity) {
    }

    @Introspected
    public record Settings(String secret) {
    }
}
