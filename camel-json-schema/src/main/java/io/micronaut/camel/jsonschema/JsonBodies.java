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

import io.micronaut.core.annotation.Internal;
import org.apache.camel.InvalidPayloadException;
import org.apache.camel.Message;
import org.apache.camel.StreamCache;

import java.io.InputStream;
import java.io.Reader;

/**
 * Reads the body of a message to validate as JSON.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class JsonBodies {

    private JsonBodies() {
    }

    /**
     * The body of a message as JSON, read without consuming it: a stream cache is reset before and after it is
     * read, and a stream that cannot be read twice is replaced with the JSON read from it, so that the route
     * still has the body after the validation.
     *
     * @param message The message
     * @return The body as JSON
     * @throws InvalidPayloadException When the body cannot be converted to a {@code String}
     */
    static String json(Message message) throws InvalidPayloadException {
        Object body = message.getBody();
        if (body instanceof StreamCache cache) {
            cache.reset();
            try {
                return message.getMandatoryBody(String.class);
            } finally {
                cache.reset();
            }
        }
        String json = message.getMandatoryBody(String.class);
        if (body instanceof InputStream || body instanceof Reader) {
            message.setBody(json);
        }
        return json;
    }
}
