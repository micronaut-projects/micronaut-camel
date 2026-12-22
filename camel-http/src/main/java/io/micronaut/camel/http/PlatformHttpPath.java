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
package io.micronaut.camel.http;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import org.jspecify.annotations.Nullable;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The path of a platform-http consumer, such as {@code /users/{id}}, matched against request paths.
 *
 * <p>A {@code {name}} placeholder matches within one path segment and is exposed as a path parameter. A
 * path that ends with {@code *}, or a consumer with {@code matchOnUriPrefix}, also matches every path
 * below it. One trailing slash of the request path is removed before it is matched, as the
 * {@code intercept-url-map} rules of Micronaut Security do, see {@link #normalize(String)}.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class PlatformHttpPath {

    /**
     * Orders the paths from the most to the least specific, comparing them segment by segment from the
     * left: at the first segment where they differ, a literal segment comes before a segment that mixes
     * text and placeholders, which comes before a placeholder, which comes before the end of an exact path,
     * which comes before the rest of a prefix path. So {@code /api/v1/users/{id}/*} comes before
     * {@code /*}, and {@code /files} before {@code /files*}. Paths that tie keep a stable order by text.
     */
    static final Comparator<PlatformHttpPath> SPECIFICITY = PlatformHttpPath::compareSpecificity;

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^/}]+)}");

    private static final int LITERAL = 0;
    private static final int MIXED = 1;
    private static final int VARIABLE = 2;
    private static final int END = 3;
    private static final int REST = 4;

    private final String path;
    private final @Nullable Pattern pattern;
    private final List<String> variables;
    private final boolean prefix;
    private final List<Segment> segments;

    private PlatformHttpPath(String path, @Nullable Pattern pattern, List<String> variables, boolean prefix,
                             List<Segment> segments) {
        this.path = path;
        this.pattern = pattern;
        this.variables = variables;
        this.prefix = prefix;
        this.segments = segments;
    }

    /**
     * @param path             The consumer path
     * @param matchOnUriPrefix Whether the path also matches the paths below it
     * @return The parsed path
     */
    static PlatformHttpPath of(String path, boolean matchOnUriPrefix) {
        String normalized = path.startsWith("/") ? path : "/" + path;
        boolean prefix = matchOnUriPrefix;
        if (normalized.endsWith("*")) {
            prefix = true;
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        List<Segment> segments = new ArrayList<>();
        for (String segment : normalized.substring(1).split("/", -1)) {
            if (!segment.isEmpty()) {
                segments.add(Segment.of(segment));
            }
        }
        List<String> variables = new ArrayList<>();
        StringBuilder regex = new StringBuilder("^");
        Matcher matcher = PLACEHOLDER.matcher(normalized);
        int last = 0;
        while (matcher.find()) {
            String literal = normalized.substring(last, matcher.start());
            regex.append(Pattern.quote(literal)).append("([^/]+)");
            variables.add(matcher.group(1));
            last = matcher.end();
        }
        boolean root = "/".equals(normalized);
        if (variables.isEmpty() && !prefix) {
            // a static path is compared as text
            return new PlatformHttpPath(normalized, null, List.of(), false, List.copyOf(segments));
        }
        if (!root) {
            regex.append(Pattern.quote(normalized.substring(last)));
        }
        if (prefix) {
            // the root path serves every path below it, another path itself and the paths below it
            regex.append(root ? "/.*" : "(?:/.*)?");
        }
        regex.append('$');
        return new PlatformHttpPath(normalized, Pattern.compile(regex.toString()), List.copyOf(variables), prefix,
            List.copyOf(segments));
    }

    /**
     * Normalizes a request path as Micronaut Security does before it matches the {@code intercept-url-map}
     * patterns ({@link StringUtils#trimTrailingSlashExceptRoot(String)}): one trailing slash is removed,
     * except from the root path. So {@code /admin/stats/} is served by the consumer of {@code /admin/stats},
     * and is protected by the rules of {@code /admin/stats}, but {@code /admin/stats//} is not served by it.
     *
     * @param requestPath The raw request path, without the server context path
     * @return The path to match
     */
    static String normalize(String requestPath) {
        if (requestPath.isEmpty()) {
            return "/";
        }
        // the trimmed path of a path that is not empty is not null
        return Objects.requireNonNullElse(StringUtils.trimTrailingSlashExceptRoot(requestPath), requestPath);
    }

    /**
     * @param requestPath The raw (percent-encoded) request path, without the server context path, and
     *                    {@linkplain #normalize(String) normalized}
     * @return The decoded path parameters, or {@code null} if the path does not match
     * @throws HttpStatusException with status {@code 400} if a path parameter is not validly percent-encoded
     */
    @Nullable Map<String, String> match(String requestPath) {
        if (pattern == null) {
            return path.equals(requestPath) ? Map.of() : null;
        }
        Matcher matcher = pattern.matcher(requestPath);
        if (!matcher.matches()) {
            return null;
        }
        if (variables.isEmpty()) {
            return Map.of();
        }
        Map<String, String> values = LinkedHashMap.newLinkedHashMap(variables.size());
        for (int i = 0; i < variables.size(); i++) {
            values.put(variables.get(i), decode(matcher.group(i + 1)));
        }
        return values;
    }

    /**
     * @return Whether the path is matched as text: it has no placeholder and is no prefix
     */
    boolean isStatic() {
        return pattern == null;
    }

    /**
     * @return The normalized path, without the {@code *} of a prefix path
     */
    String path() {
        return path;
    }

    /**
     * @return Whether the path also matches the paths below it
     */
    boolean isPrefix() {
        return prefix;
    }

    /**
     * @return The names of the placeholders
     */
    List<String> variables() {
        return variables;
    }

    @Override
    public String toString() {
        return prefix ? path + "*" : path;
    }

    private static int compareSpecificity(PlatformHttpPath a, PlatformHttpPath b) {
        int size = Math.max(a.segments.size(), b.segments.size()) + 1;
        for (int i = 0; i < size; i++) {
            Segment sa = a.segmentAt(i);
            Segment sb = b.segmentAt(i);
            int result = Integer.compare(sa.rank(), sb.rank());
            if (result != 0) {
                return result;
            }
            if (sa.rank() == MIXED) {
                // more literal text in the segment is more specific
                result = Integer.compare(sb.literalLength(), sa.literalLength());
                if (result != 0) {
                    return result;
                }
            }
            if (sa.rank() == END || sa.rank() == REST) {
                break;
            }
        }
        return a.toString().compareTo(b.toString());
    }

    private Segment segmentAt(int index) {
        if (index < segments.size()) {
            return segments.get(index);
        }
        return prefix ? Segment.REST_SEGMENT : Segment.END_SEGMENT;
    }

    private static String decode(String segment) {
        try {
            // a path segment keeps '+' as is, unlike a form value
            return URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Malformed path parameter: " + segment);
        }
    }

    /**
     * A segment of a consumer path, ranked for {@link #SPECIFICITY}.
     *
     * @param rank          The rank, lower is more specific
     * @param literalLength The length of the literal text of the segment
     */
    private record Segment(int rank, int literalLength) {

        static final Segment END_SEGMENT = new Segment(END, 0);
        static final Segment REST_SEGMENT = new Segment(REST, 0);

        static Segment of(String segment) {
            Matcher matcher = PLACEHOLDER.matcher(segment);
            int placeholders = 0;
            int placeholderLength = 0;
            while (matcher.find()) {
                placeholders++;
                placeholderLength += matcher.end() - matcher.start();
            }
            if (placeholders == 0) {
                return new Segment(LITERAL, segment.length());
            }
            int literalLength = segment.length() - placeholderLength;
            return new Segment(literalLength == 0 ? VARIABLE : MIXED, literalLength);
        }
    }
}
