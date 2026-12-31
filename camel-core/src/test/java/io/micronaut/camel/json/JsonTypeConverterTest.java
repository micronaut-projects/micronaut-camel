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
import io.micronaut.json.JsonMapper;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.NoTypeConversionAvailableException;
import org.apache.camel.TypeConversionException;
import org.apache.camel.TypeConverter;
import org.apache.camel.converter.stream.InputStreamCache;
import org.apache.camel.support.TypeConverterSupport;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "JsonTypeConverterTest")
class JsonTypeConverterTest {

    @Inject
    CamelContext camelContext;

    @Inject
    JsonMapper jsonMapper;

    TypeConverter converter() {
        return camelContext.getTypeConverter();
    }

    @Test
    void convertsJsonToSerdeableTypes() {
        assertEquals(new Book("Camel", 100), converter().convertTo(Book.class, "{\"title\":\"Camel\",\"pages\":100}"));
        assertEquals(new Book("Camel", 100), converter().convertTo(Book.class, "{\"title\":\"Camel\",\"pages\":100}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(new Book("Camel", 100), converter().convertTo(Book.class,
            new ByteArrayInputStream("{\"title\":\"Camel\",\"pages\":100}".getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void convertsSerdeableTypesToJson() {
        assertEquals("{\"title\":\"Camel\",\"pages\":100}", converter().convertTo(String.class, new Book("Camel", 100)));
    }

    @Test
    void convertsSerdeableTypesToMapsAndBack() {
        assertEquals(Map.of("title", "Camel", "pages", 100), converter().convertTo(Map.class, new Book("Camel", 100)));
        assertEquals(new Book("Camel", 100), converter().convertTo(Book.class, Map.of("title", "Camel", "pages", 100)));
    }

    @Test
    void leavesOtherTypesToCamel() {
        assertEquals("Note[text=hello]", converter().convertTo(String.class, new Note("hello")));
        assertNull(converter().tryConvertTo(Book.class, "not json"));
    }

    @Test
    void contentThatIsNoJsonDoesNotPreventLaterConversions() {
        // Camel remembers the types that no converter converts, but here the content decides, not the types
        byte[] text = "not json".getBytes(StandardCharsets.UTF_8);
        byte[] json = "{\"title\":\"Camel\",\"pages\":100}".getBytes(StandardCharsets.UTF_8);

        assertNull(converter().convertTo(Late.class, "not json"));
        assertEquals(new Late("Camel", 100), converter().convertTo(Late.class, "{\"title\":\"Camel\",\"pages\":100}"));
        assertThrows(NoTypeConversionAvailableException.class, () -> converter().mandatoryConvertTo(Late.class, "not json"));

        assertNull(converter().convertTo(Late.class, text));
        assertEquals(new Late("Camel", 100), converter().convertTo(Late.class, json));

        assertNull(converter().convertTo(Late.class, new ByteArrayInputStream(text)));
        assertEquals(new Late("Camel", 100), converter().convertTo(Late.class, new ByteArrayInputStream(json)));
    }

    @Test
    void contentThatIsNoJsonIsLeftToTheOtherConverters() {
        camelContext.getTypeConverterRegistry().addTypeConverter(FromObject.class, Object.class, new TypeConverterSupport() {
            @Override
            public <T> T convertTo(Class<T> type, Exchange exchange, Object value) {
                return type.cast(new FromObject(value.toString()));
            }
        });

        assertEquals(new FromObject("not json"), converter().convertTo(FromObject.class, "not json"));
    }

    @Test
    void failsForInvalidJson() {
        assertThrows(TypeConversionException.class, () -> converter().convertTo(Book.class, "{\"title\":"));
    }

    @Test
    void skipsOnlyACompleteByteOrderMark() {
        byte[] json = "{\"title\":\"Camel\",\"pages\":100}".getBytes(StandardCharsets.UTF_8);
        byte[] withBom = concat(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, json);
        byte[] partialBom = concat(new byte[] {(byte) 0xEF}, json);

        assertEquals(new Book("Camel", 100), converter().convertTo(Book.class, withBom));
        assertEquals(new Book("Camel", 100), converter().convertTo(Book.class, new ByteArrayInputStream(withBom)));
        assertEquals(new Book("Camel", 100), converter().convertTo(Book.class, "\uFEFF{\"title\":\"Camel\",\"pages\":100}"));
        assertNull(converter().tryConvertTo(Book.class, partialBom));
        assertNull(converter().tryConvertTo(Book.class, new ByteArrayInputStream(partialBom)));
    }

    @Test
    void leavesStreamCachesReadable() throws Exception {
        byte[] json = "{\"title\":\"Camel\",\"pages\":100}".getBytes(StandardCharsets.UTF_8);
        InputStreamCache cache = new InputStreamCache(json);

        assertEquals(new Book("Camel", 100), converter().convertTo(Book.class, cache));
        assertArrayEquals(json, cache.readAllBytes(), "the cache is reset after the conversion");

        cache.reset();
        InputStreamCache xml = new InputStreamCache("<book/>".getBytes(StandardCharsets.UTF_8));
        assertNull(converter().tryConvertTo(Book.class, xml));
        assertEquals("<book/>", new String(xml.readAllBytes(), StandardCharsets.UTF_8));
    }

    @Test
    void readsOnlyStreamsItCanResetAndNeverClosesThem() {
        byte[] json = "{\"title\":\"Camel\",\"pages\":100}".getBytes(StandardCharsets.UTF_8);
        TrackingStream resettable = new TrackingStream(json, true);
        TrackingStream oneShot = new TrackingStream(json, false);

        assertEquals(new Book("Camel", 100), converter().convertTo(Book.class, resettable));
        assertFalse(resettable.closed, "the body stream belongs to the caller");
        assertNull(converter().tryConvertTo(Book.class, oneShot));
        assertEquals(0, oneShot.position(), "a stream that cannot be reset is not read");
    }

    @Test
    void readsAStreamOnlyUpToItsFirstCharacter() throws IOException {
        // the rest of the stream is not available yet, as with a socket: the peek must not wait for it
        PartialStream xml = new PartialStream("\uFEFF \n<book/>".getBytes(StandardCharsets.UTF_8), 6);
        PartialStream json = new PartialStream("\n {\"title\":\"Camel\"}".getBytes(StandardCharsets.UTF_8), 3);

        assertNull(converter().tryConvertTo(Book.class, xml));
        assertEquals(0, xml.position(), "the stream is reset");
        assertFalse(JsonTypeConverter.startsWithObject(xml));
        assertTrue(JsonTypeConverter.startsWithObject(json));
    }

    @Test
    void convertsOnlySerdeableObjectsToMaps() {
        assertNull(converter().tryConvertTo(Map.class, Size.LARGE));
    }

    @Test
    void leavesStreamsThatAreNotJsonObjectsUnread() throws Exception {
        JsonTypeConverter jsonConverter = new JsonTypeConverter(jsonMapper);
        for (String content : List.of("<book><title>Camel</title></book>", "  [{\"title\":\"Camel\",\"pages\":100}]", "")) {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            ByteArrayInputStream in = new ByteArrayInputStream(bytes);

            assertNull(jsonConverter.convertTo(Book.class, null, in), content);
            // the other converters can still read the stream
            assertArrayEquals(bytes, in.readAllBytes(), content);
        }
    }

    @Test
    void neverReadsAStreamItCannotReset() throws Exception {
        JsonTypeConverter jsonConverter = new JsonTypeConverter(jsonMapper);
        byte[] bytes = "{\"title\":\"Camel\",\"pages\":100}".getBytes(StandardCharsets.UTF_8);
        InputStream in = new FilterInputStream(new ByteArrayInputStream(bytes)) {
            @Override
            public boolean markSupported() {
                return false;
            }
        };

        assertNull(jsonConverter.convertTo(Book.class, null, in));
        assertArrayEquals(bytes, in.readAllBytes());
    }

    @Test
    void convertsCachedStreams() {
        byte[] bytes = "\n {\"title\":\"Camel\",\"pages\":100}".getBytes(StandardCharsets.UTF_8);
        assertEquals(new Book("Camel", 100), converter().convertTo(Book.class, new InputStreamCache(bytes)));
    }

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] bytes = new byte[first.length + second.length];
        System.arraycopy(first, 0, bytes, 0, first.length);
        System.arraycopy(second, 0, bytes, first.length, second.length);
        return bytes;
    }

    @Serdeable
    public enum Size {
        SMALL, LARGE
    }

    static final class TrackingStream extends ByteArrayInputStream {
        private final boolean resettable;
        boolean closed;

        TrackingStream(byte[] bytes, boolean resettable) {
            super(bytes);
            this.resettable = resettable;
        }

        @Override
        public boolean markSupported() {
            return resettable;
        }

        int position() {
            return pos;
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    /**
     * A stream that can be reset, of which only the first bytes are available: reading more fails.
     */
    static final class PartialStream extends ByteArrayInputStream {
        private final int available;

        PartialStream(byte[] bytes, int available) {
            super(bytes);
            this.available = available;
        }

        @Override
        public synchronized int read() {
            assertTrue(pos < available, "read past the available bytes");
            return super.read();
        }

        @Override
        public synchronized int read(byte[] bytes, int offset, int length) {
            assertTrue(pos + Math.min(length, count - pos) <= available, "read past the available bytes");
            return super.read(bytes, offset, length);
        }

        int position() {
            return pos;
        }
    }

    @Serdeable
    public record Book(String title, int pages) {
    }

    @Serdeable
    public record Late(String title, int pages) {
    }

    @Serdeable
    public record FromObject(String title) {
    }

    public record Note(String text) {
    }
}
