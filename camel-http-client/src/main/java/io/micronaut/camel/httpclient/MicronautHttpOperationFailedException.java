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
package io.micronaut.camel.httpclient;

import org.apache.camel.http.base.HttpOperationFailedException;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The exception of a {@code micronaut-http} request whose response has an error status, unless the endpoint
 * sets {@code throwExceptionOnFailure=false}. It is the {@link HttpOperationFailedException} of Camel's HTTP
 * components, so that the error handlers of the routes that use them also apply to this component.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public class MicronautHttpOperationFailedException extends HttpOperationFailedException {

    private final Map<String, List<String>> allResponseHeaders;

    /**
     * @param uri             The URI of the request
     * @param statusCode      The status of the response
     * @param statusText      The reason phrase of the response
     * @param responseBody    The body of the response
     * @param responseHeaders The headers of the response
     */
    public MicronautHttpOperationFailedException(String uri, int statusCode, @Nullable String statusText,
                                                 @Nullable String responseBody, Map<String, List<String>> responseHeaders) {
        super(uri, statusCode, statusText, location(responseHeaders), joined(responseHeaders), responseBody);
        this.allResponseHeaders = Map.copyOf(responseHeaders);
    }

    /**
     * @return The headers of the response, with all their values
     */
    public Map<String, List<String>> getAllResponseHeaders() {
        return allResponseHeaders;
    }

    private static @Nullable String location(Map<String, List<String>> headers) {
        for (Map.Entry<String, List<String>> header : headers.entrySet()) {
            if ("Location".equalsIgnoreCase(header.getKey()) && !header.getValue().isEmpty()) {
                return header.getValue().get(0);
            }
        }
        return null;
    }

    private static Map<String, String> joined(Map<String, List<String>> headers) {
        Map<String, String> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        headers.forEach((name, values) -> result.put(name, String.join(", ", values)));
        return result;
    }
}
