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

import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Builds the relative URI of a request, which the HTTP client resolves against the URL of the service, so that
 * neither the endpoint nor the message headers can change the server the request is sent to.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class RequestUris {

    private RequestUris() {
    }

    /**
     * Builds the relative URI of a request: the path of the endpoint, the path of the message appended to it, and
     * the query. The result is always an absolute path, with a single leading slash, so that a path such as
     * {@code //host/path} is not a network-path reference that replaces the server, and its segments may not be
     * {@code .} or {@code ..}, which would leave the path of the endpoint.
     *
     * @param endpointPath The path of the endpoint
     * @param messagePath  The path of the message, from the {@code CamelHttpPath} header
     * @param query        The query, without or with a leading {@code ?}
     * @return The relative URI
     * @throws IllegalArgumentException if the path has a dot segment, or the URI is not a relative reference
     */
    static String requestUri(String endpointPath, @Nullable String messagePath, @Nullable String query) {
        String path = join(endpointPath, messagePath);
        int start = 0;
        while (start < path.length() && (path.charAt(start) == '/' || path.charAt(start) == '\\')) {
            start++;
        }
        StringBuilder uri = new StringBuilder(path.length() + 1).append('/').append(path, start, path.length());
        checkSegments(uri);
        String q = query == null ? "" : stripQuestionMarks(query);
        if (!q.isEmpty()) {
            uri.append('?').append(q);
        }
        String result = uri.toString();
        URI parsed = URI.create(result);
        if (parsed.getScheme() != null || parsed.getRawAuthority() != null) {
            throw new IllegalArgumentException("The request URI must be relative to the service: " + result);
        }
        return result;
    }

    private static String join(String endpointPath, @Nullable String messagePath) {
        if (messagePath == null || messagePath.isEmpty()) {
            return endpointPath;
        }
        if (endpointPath.isEmpty()) {
            return messagePath;
        }
        int end = endpointPath.length();
        while (end > 0 && endpointPath.charAt(end - 1) == '/') {
            end--;
        }
        int start = 0;
        while (start < messagePath.length() && messagePath.charAt(start) == '/') {
            start++;
        }
        return endpointPath.substring(0, end) + '/' + messagePath.substring(start);
    }

    private static void checkSegments(CharSequence path) {
        int queryOrFragment = indexOfAny(path, '?', '#');
        String segments = path.subSequence(0, queryOrFragment < 0 ? path.length() : queryOrFragment).toString();
        for (String segment : segments.split("[/\\\\]")) {
            if (segment.isEmpty()) {
                continue;
            }
            String decoded = decode(segment);
            if (".".equals(decoded) || "..".equals(decoded)) {
                throw new IllegalArgumentException("The request path must not have a '" + decoded + "' segment: " + segments);
            }
        }
    }

    private static String decode(String segment) {
        if (segment.indexOf('%') < 0) {
            return segment;
        }
        try {
            return URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // not a valid encoding: the HTTP client rejects it
            return segment;
        }
    }

    private static int indexOfAny(CharSequence text, char first, char second) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == first || c == second) {
                return i;
            }
        }
        return -1;
    }

    private static String stripQuestionMarks(String query) {
        int start = 0;
        while (start < query.length() && query.charAt(start) == '?') {
            start++;
        }
        return query.substring(start);
    }
}
