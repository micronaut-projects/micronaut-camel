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
import org.apache.camel.Exchange;
import org.apache.camel.TypeConverter;
import org.apache.camel.spi.TypeConverterRegistry;
import org.apache.camel.support.TypeConverterSupport;
import org.jspecify.annotations.Nullable;

import java.io.InputStream;

/**
 * A fallback type converter that keeps Camel from remembering that text, bytes or a stream cannot be converted to a
 * serializable type.
 *
 * <p>Camel remembers the types that no converter converts, and does not ask the fallback converters for them again.
 * The {@link JsonTypeConverter} converts JSON objects only, so whether it converts depends on the content: without this
 * converter, one message that is not JSON would prevent the conversion of all later messages. This converter answers
 * that the conversion missed, which Camel does not remember, but which ends its search. It must therefore be
 * the first fallback converter that is registered, which Camel asks last.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class JsonMissTypeConverter extends TypeConverterSupport {

    private final TypeConverterRegistry registry;

    /**
     * @param registry The registry that the converter is added to
     */
    public JsonMissTypeConverter(TypeConverterRegistry registry) {
        this.registry = registry;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> @Nullable T convertTo(Class<T> type, @Nullable Exchange exchange, @Nullable Object value) {
        if ((value instanceof CharSequence || value instanceof byte[] || value instanceof InputStream)
            && JsonTypeConverter.isDeserializable(type)
            // Camel tries the converters of any object after the fallback converters
            && registry.lookup(type, Object.class) == null) {
            return (T) TypeConverter.MISS_VALUE;
        }
        return null;
    }
}
