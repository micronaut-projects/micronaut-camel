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

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The headers that apply to a single connection (RFC 9110, section 7.6.1), which a client must not forward
 * from one connection to another: the standard ones, and those that the {@code Connection} header names.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class HopByHopHeaders {

    /**
     * The standard hop-by-hop headers, in lower case.
     */
    private static final Set<String> STANDARD = Set.of("connection", "keep-alive", "proxy-connection", "te", "trailer",
        "transfer-encoding", "upgrade", "proxy-authenticate", "proxy-authorization");

    private final Set<String> names;

    private HopByHopHeaders(Set<String> names) {
        this.names = names;
    }

    /**
     * @param connectionValues The values of the {@code Connection} header, if any
     * @return The hop-by-hop headers of a message with these {@code Connection} values
     */
    static HopByHopHeaders of(@Nullable Collection<?> connectionValues) {
        if (connectionValues == null || connectionValues.isEmpty()) {
            return new HopByHopHeaders(STANDARD);
        }
        Set<String> names = new HashSet<>(STANDARD);
        for (Object value : connectionValues) {
            if (value == null) {
                continue;
            }
            for (String name : value.toString().split(",")) {
                String trimmed = name.trim();
                if (!trimmed.isEmpty()) {
                    names.add(trimmed.toLowerCase(Locale.ROOT));
                }
            }
        }
        return new HopByHopHeaders(names);
    }

    /**
     * @param name The name of a header
     * @return Whether the header is hop-by-hop
     */
    boolean contains(String name) {
        return names.contains(name.toLowerCase(Locale.ROOT));
    }
}
