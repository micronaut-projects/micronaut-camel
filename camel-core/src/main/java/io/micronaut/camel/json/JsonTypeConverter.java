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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.apache.camel.Exchange;
import org.apache.camel.StreamCache;
import org.apache.camel.TypeConversionException;
import org.apache.camel.support.TypeConverterSupport;
import org.jspecify.annotations.Nullable;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A fallback type converter between the types that Micronaut Serialization serializes
 * ({@code @Serdeable} types) and JSON:
 *
 * <ul>
 *     <li>JSON objects in a {@code String}, {@code byte[]} or {@code InputStream} to a serializable type: the
 *     converter looks at the first character (after a UTF-8 byte order mark) first, and converts only JSON objects,
 *     so the other converters can convert other content, such as XML; it reads only streams that it can reset, such
 *     as Camel's stream caches, peeks at most 8 KB, resets a stream cache after reading it, and never
 *     closes the stream</li>
 *     <li>a serializable type to a JSON {@code String}, instead of its {@code toString()}</li>
 *     <li>a serializable type to a {@code Map}</li>
 * </ul>
 *
 * <p>Maps to serializable types are converted by the Micronaut conversion service already.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class JsonTypeConverter extends TypeConverterSupport {

    private static final String SERIALIZABLE = "io.micronaut.serde.annotation.Serdeable$Serializable";
    private static final String DESERIALIZABLE = "io.micronaut.serde.annotation.Serdeable$Deserializable";

    // the bytes read to find the first character of a stream
    private static final int PEEK_LIMIT = 8192;
    // the byte order mark of UTF-8
    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private final JsonMapper jsonMapper;

    /**
     * @param jsonMapper The JSON mapper
     */
    JsonTypeConverter(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> @Nullable T convertTo(Class<T> type, @Nullable Exchange exchange, @Nullable Object value)
        throws TypeConversionException {
        if (value == null) {
            return null;
        }
        try {
            if (type == String.class) {
                return isSerdeable(value.getClass(), SERIALIZABLE) ? (T) jsonMapper.writeValueAsString(value) : null;
            }
            if (Map.class.isAssignableFrom(type) && type.isAssignableFrom(LinkedHashMap.class)) {
                return (T) toMap(value);
            }
            return isDeserializable(type) && !type.isInstance(value) ? read(value, type) : null;
        } catch (IOException | RuntimeException e) {
            throw new TypeConversionException(value, type, e);
        }
    }

    private @Nullable Map<String, Object> toMap(Object value) throws IOException {
        if (value instanceof Map<?, ?> || !isSerdeable(value.getClass(), SERIALIZABLE)) {
            return null;
        }
        JsonNode tree = jsonMapper.writeValueToTree(value);
        // a type written as a string or a number, such as an enum, is no map
        return tree.isObject() ? jsonMapper.readValueFromTree(tree, Argument.mapOf(String.class, Object.class)) : null;
    }

    private <T> @Nullable T read(Object value, Class<T> type) throws IOException {
        if (value instanceof CharSequence text) {
            if (!isJsonObject(text)) {
                return null;
            }
            String json = text.toString();
            return jsonMapper.readValue(json.charAt(0) == '\uFEFF' ? json.substring(1) : json, type);
        }
        if (value instanceof byte[] bytes) {
            return isJsonObject(bytes, bytes.length) ? jsonMapper.readValue(bytes, type) : null;
        }
        return value instanceof InputStream in ? readStream(in, type) : null;
    }

    /**
     * Reads a JSON object from a stream that can be reset, without closing it. Other streams are left to the other
     * converters, which could not read them any more.
     */
    private <T> @Nullable T readStream(InputStream in, Class<T> type) throws IOException {
        if (in instanceof StreamCache cache) {
            boolean object;
            try {
                object = startsWithObject(in);
            } finally {
                cache.reset();
            }
            if (!object) {
                return null;
            }
            try (InputStream body = new NonClosingInputStream(in)) {
                return jsonMapper.readValue(body, type);
            } finally {
                // the body stays readable
                cache.reset();
            }
        }
        if (!in.markSupported()) {
            return null;
        }
        in.mark(PEEK_LIMIT);
        boolean object;
        try {
            object = startsWithObject(in);
        } finally {
            in.reset();
        }
        return object ? jsonMapper.readValue(new NonClosingInputStream(in), type) : null;
    }

    /**
     * Reads a stream up to its first character after the whitespace and a complete UTF-8 byte order mark, and at most
     * {@value #PEEK_LIMIT} bytes, so that a stream whose first byte is not JSON is handed back at once, even if more of
     * it is not available yet.
     */
    static boolean startsWithObject(InputStream in) throws IOException {
        int b = in.read();
        int read = 1;
        if (b == (BOM[0] & 0xFF)) {
            if (in.read() != (BOM[1] & 0xFF) || in.read() != (BOM[2] & 0xFF)) {
                return false;
            }
            b = in.read();
            read += 3;
        }
        while (b == ' ' || b == '\t' || b == '\n' || b == '\r') {
            if (read >= PEEK_LIMIT) {
                return false;
            }
            b = in.read();
            read++;
        }
        return b == '{';
    }

    /**
     * Whether bytes hold a JSON object, from their first character after the whitespace and a complete UTF-8 byte
     * order mark.
     */
    static boolean isJsonObject(byte[] bytes, int length) {
        int start = length >= BOM.length && bytes[0] == BOM[0] && bytes[1] == BOM[1] && bytes[2] == BOM[2] ? BOM.length : 0;
        for (int i = start; i < length; i++) {
            byte b = bytes[i];
            if (b != ' ' && b != '\t' && b != '\n' && b != '\r') {
                return b == '{';
            }
        }
        return false;
    }

    /**
     * @param type The type
     * @return Whether JSON can be converted to the type
     */
    static boolean isDeserializable(Class<?> type) {
        return isSerdeable(type, DESERIALIZABLE);
    }

    private static boolean isSerdeable(Class<?> type, String annotation) {
        if (type.isPrimitive() || type.isArray() || type.getName().startsWith("java.")) {
            return false;
        }
        return BeanIntrospector.SHARED.findIntrospection(type)
            .map(introspection -> isSerdeable(introspection, annotation))
            .orElse(false);
    }

    private static boolean isSerdeable(BeanIntrospection<?> introspection, String annotation) {
        return introspection.hasStereotype(annotation);
    }

    private static boolean isJsonObject(CharSequence text) {
        for (int i = !text.isEmpty() && text.charAt(0) == '\uFEFF' ? 1 : 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isWhitespace(c)) {
                return c == '{';
            }
        }
        return false;
    }

    /**
     * A stream whose {@link #close()} leaves the stream it reads open, as the stream is the body of the exchange.
     */
    private static final class NonClosingInputStream extends FilterInputStream {

        NonClosingInputStream(InputStream in) {
            super(in);
        }

        @Override
        public void close() {
            // the caller closes the stream
        }
    }
}
