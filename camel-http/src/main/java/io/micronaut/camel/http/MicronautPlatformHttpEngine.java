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

import io.micronaut.context.env.Environment;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpVersion;
import io.micronaut.http.MediaType;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.server.exceptions.NotAcceptableException;
import io.micronaut.http.server.exceptions.NotAllowedException;
import io.micronaut.http.server.exceptions.UnsupportedMediaException;
import io.micronaut.runtime.event.annotation.EventListener;
import io.micronaut.runtime.server.event.ServerStartupEvent;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.Processor;
import org.apache.camel.component.platform.http.PlatformHttpConstants;
import org.apache.camel.component.platform.http.PlatformHttpEndpoint;
import org.apache.camel.component.platform.http.spi.PlatformHttpConsumer;
import org.apache.camel.component.platform.http.spi.PlatformHttpEngine;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The Camel {@link PlatformHttpEngine} of a Micronaut application: the {@code platform-http} component,
 * and therefore the REST DSL, serves its endpoints with the Micronaut HTTP server.
 *
 * <p>The engine is the bean named {@code platform-http-engine}, which the
 * {@code platform-http} component looks up in the Camel registry. Each consumer registers its path when
 * its route starts and removes it when the route stops. Requests are dispatched to the consumers by an
 * HTTP server filter, when no Micronaut route matches the request.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Named(PlatformHttpConstants.PLATFORM_HTTP_ENGINE_NAME)
public final class MicronautPlatformHttpEngine implements PlatformHttpEngine {

    private static final Comparator<MicronautPlatformHttpConsumer> BY_SPECIFICITY =
        Comparator.comparing(MicronautPlatformHttpConsumer::getHttpPath, PlatformHttpPath.SPECIFICITY);

    private static final String WILDCARD = "*";

    /**
     * The most media ranges of a request whose types in a range a route produces are checked on their own, so that the
     * cost of a request stays linear in the length of its {@code Accept} header.
     */
    private static final int MAX_RANGE_CANDIDATES = 16;

    private final Object lock = new Object();
    private final AtomicReference<Routes> routes = new AtomicReference<>(Routes.EMPTY);
    private volatile int port;

    /**
     * @param environment The environment, for the configured server port
     */
    MicronautPlatformHttpEngine(Environment environment) {
        this.port = Math.max(0, environment.getProperty("micronaut.server.port", Integer.class, 0));
    }

    @Override
    public PlatformHttpConsumer createConsumer(PlatformHttpEndpoint endpoint, Processor processor) {
        return new MicronautPlatformHttpConsumer(endpoint, processor, this);
    }

    /**
     * @return The port of the HTTP server once it has started, otherwise the configured port, or 0 if the
     * port is chosen at random
     */
    @Override
    public int getServerPort() {
        return port;
    }

    /**
     * @return The consumers currently serving requests, most specific path first
     */
    public List<PlatformHttpConsumer> getConsumers() {
        return List.copyOf(routes.get().all());
    }

    /**
     * Records the port the HTTP server listens on.
     *
     * @param event The server startup event
     */
    @EventListener
    void onServerStartup(ServerStartupEvent event) {
        port = event.getSource().getPort();
    }

    /**
     * @param consumer A started consumer
     */
    void register(MicronautPlatformHttpConsumer consumer) {
        synchronized (lock) {
            List<MicronautPlatformHttpConsumer> all = new ArrayList<>(routes.get().all());
            all.add(consumer);
            routes.set(Routes.of(all));
        }
    }

    /**
     * @param consumer A stopped consumer
     */
    void unregister(MicronautPlatformHttpConsumer consumer) {
        synchronized (lock) {
            List<MicronautPlatformHttpConsumer> all = new ArrayList<>(routes.get().all());
            if (all.remove(consumer)) {
                routes.set(Routes.of(all));
            }
        }
    }

    /**
     * @return Whether any consumer is registered
     */
    boolean hasConsumers() {
        return !routes.get().all().isEmpty();
    }

    /**
     * Finds the consumer for a request.
     *
     * @param request The request
     * @param path    The raw request path without the server context path
     * @return The consumer and its path parameters, or {@code null} if no consumer serves the path
     * @throws NotAllowedException       if consumers serve the path, but not with the request method
     * @throws UnsupportedMediaException if no consumer serving the path and method consumes the content type,
     *                                   and none that consumes it refuses the request for its Accept header
     * @throws NotAcceptableException    if no consumer serving the path and method produces an acceptable type
     * @throws io.micronaut.http.exceptions.HttpStatusException with status {@code 400} if a path parameter
     *                                   is malformed
     */
    @Nullable Dispatch resolve(HttpRequest<?> request, String path) {
        String normalized = PlatformHttpPath.normalize(path);
        Routes current = routes.get();
        Resolution resolution = new Resolution(request);
        List<MicronautPlatformHttpConsumer> exact = current.statics().get(normalized);
        if (exact != null) {
            for (MicronautPlatformHttpConsumer consumer : exact) {
                if (resolution.accepts(consumer)) {
                    return new Dispatch(consumer, Map.of());
                }
            }
        }
        for (MicronautPlatformHttpConsumer consumer : current.dynamic()) {
            Map<String, String> pathParameters = consumer.getHttpPath().match(normalized);
            if (pathParameters != null && resolution.accepts(consumer)) {
                return new Dispatch(consumer, pathParameters);
            }
        }
        resolution.reject();
        return null;
    }

    /**
     * Whether a produced type is acceptable: the most specific media range of the {@code Accept} header
     * that matches it has a quality above zero (RFC 9110, section 12.5.1), so {@code application/*;q=0}
     * refuses JSON even when {@code *}{@code /*} accepts everything else, and {@code text/plain;format=flowed}
     * refuses a route that produces {@code text/plain;format=fixed}.
     *
     * <p>A route that produces a range, such as {@code *}{@code /*;charset=UTF-8}, can return any type in it, so it is
     * acceptable if one of them is: {@code text/*, application/json;q=0} refuses JSON, but accepts the text. Only the
     * types of the first {@value #MAX_RANGE_CANDIDATES} media ranges the request wants in the range are checked.</p>
     */
    static boolean isAcceptable(MediaType produced, Collection<MediaType> accept) {
        if (!isRange(produced)) {
            return isAcceptableRepresentation(produced, accept);
        }
        int candidates = 0;
        for (MediaType requested : accept) {
            // the types of the route in a range the request wants
            if (isWanted(requested) && inRange(produced, requested)) {
                if (isAcceptableRepresentation(intersection(produced, requested), accept)) {
                    return true;
                }
                candidates++;
                if (candidates == MAX_RANGE_CANDIDATES) {
                    return false;
                }
            }
        }
        return false;
    }

    /**
     * Whether the most specific media range of the {@code Accept} header for a representation has a quality above
     * zero. A representation that is itself a range stands for its types that no narrower media range names, so only
     * the media ranges that hold all of it decide.
     */
    private static boolean isAcceptableRepresentation(MediaType representation, Collection<MediaType> accept) {
        boolean range = isRange(representation);
        MediaType closest = null;
        Specificity closestSpecificity = null;
        for (MediaType requested : accept) {
            if (range ? holds(requested, representation) : inRange(representation, requested)) {
                Specificity specificity = Specificity.of(requested);
                if (closestSpecificity == null || specificity.compareTo(closestSpecificity) > 0) {
                    closest = requested;
                    closestSpecificity = specificity;
                }
            }
        }
        return closest != null && isWanted(closest);
    }

    private static boolean isRange(MediaType type) {
        return WILDCARD.equals(type.getType()) || WILDCARD.equals(type.getSubtype());
    }

    private static boolean isWanted(MediaType requested) {
        return requested.getQualityAsNumber().compareTo(BigDecimal.ZERO) > 0;
    }

    /**
     * @return The types that a range a route produces and a media range of the request have in common, with the
     * parameters of both
     */
    private static MediaType intersection(MediaType produced, MediaType requested) {
        String type = WILDCARD.equals(produced.getType()) ? requested.getType() : produced.getType();
        String subtype = WILDCARD.equals(produced.getSubtype()) ? requested.getSubtype() : produced.getSubtype();
        Map<String, String> parameters = parameters(produced);
        parameters(requested).forEach(parameters::putIfAbsent);
        return new MediaType(type + "/" + subtype, parameters);
    }

    /**
     * @return Whether a media range holds every type of a range: its type and subtype are the same or a wildcard, and
     * the range has each of its parameters, with the same value
     */
    private static boolean holds(MediaType requested, MediaType range) {
        if (!holds(requested.getType(), range.getType()) || !holds(requested.getSubtype(), range.getSubtype())) {
            return false;
        }
        boolean textPlain = isTextPlain(range) || isTextPlain(requested);
        Map<String, String> declared = parameters(range);
        for (Map.Entry<String, String> parameter : parameters(requested).entrySet()) {
            String value = declared.get(parameter.getKey());
            if (value == null || !sameValue(textPlain, parameter.getKey(), value, parameter.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean holds(String requested, String name) {
        return WILDCARD.equals(requested) || requested.equalsIgnoreCase(name);
    }

    /**
     * Whether a produced type is in a media range of the {@code Accept} header: their types and subtypes match, and a
     * range with parameters only holds the types with the same parameters (RFC 9110, section 12.5.1). A route that
     * produces a range, such as {@code text/*}, can produce a type with any parameter it does not declare, but not
     * with another value of one it declares, such as another charset.
     */
    private static boolean inRange(MediaType produced, MediaType requested) {
        if (!produced.matches(requested) && !requested.matches(produced)) {
            return false;
        }
        boolean range = isRange(produced);
        boolean textPlain = isTextPlain(produced) || isTextPlain(requested);
        Map<String, String> offered = parameters(produced);
        for (Map.Entry<String, String> parameter : parameters(requested).entrySet()) {
            String value = offered.get(parameter.getKey());
            if (value == null ? !range : !sameValue(textPlain, parameter.getKey(), value, parameter.getValue())) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return Whether two values of a parameter are the same: the names of charsets are case-insensitive (RFC 9110,
     * section 8.3.2), and so are the {@code format} and {@code delsp} values of {@code text/plain} (RFC 3676,
     * section 4), while other values, such as the boundary of a multipart type, may be case-sensitive
     */
    private static boolean sameValue(boolean textPlain, String name, String value, String other) {
        boolean caseInsensitive = "charset".equals(name) || textPlain && ("format".equals(name) || "delsp".equals(name));
        return caseInsensitive ? value.equalsIgnoreCase(other) : value.equals(other);
    }

    private static boolean isTextPlain(MediaType type) {
        return "text".equalsIgnoreCase(type.getType()) && "plain".equalsIgnoreCase(type.getSubtype());
    }

    /**
     * @return The parameters of a media type, with their names in lower case and their values unquoted, without its
     * quality
     */
    private static Map<String, String> parameters(MediaType type) {
        Map<String, String> parameters = new HashMap<>();
        type.getParametersMap().forEach((name, value) -> {
            String key = name.toString().toLowerCase(Locale.ROOT);
            if (!"q".equals(key)) {
                parameters.put(key, unquote(value));
            }
        });
        return parameters;
    }

    /**
     * @return The value of a parameter, a quoted string and a token with the same text being the same value
     * (RFC 9110, section 5.6.6)
     */
    private static String unquote(String value) {
        if (value.length() < 2 || value.charAt(0) != '"' || value.charAt(value.length() - 1) != '"') {
            return value;
        }
        StringBuilder text = new StringBuilder(value.length() - 2);
        boolean escaped = false;
        for (int i = 1; i < value.length() - 1; i++) {
            char c = value.charAt(i);
            if (c == '\\' && !escaped) {
                // a backslash quotes the next character
                escaped = true;
            } else {
                text.append(c);
                escaped = false;
            }
        }
        return text.toString();
    }

    /**
     * The consumers of a request that do not serve it, and why.
     */
    private static final class Resolution {

        private final HttpRequest<?> request;
        private final String method;
        private boolean pathMatched;
        private @Nullable Set<String> allowed;
        private @Nullable Set<String> consumable;
        private @Nullable Set<String> producible;
        private @Nullable MediaType contentType;
        private boolean contentTypeRead;
        private @Nullable Collection<MediaType> accept;

        Resolution(HttpRequest<?> request) {
            this.request = request;
            this.method = request.getMethodName();
        }

        boolean accepts(MicronautPlatformHttpConsumer consumer) {
            pathMatched = true;
            if (!consumer.allowsMethod(method)) {
                if (allowed == null) {
                    allowed = new LinkedHashSet<>();
                }
                allowed.addAll(consumer.getAllowedMethods());
                return false;
            }
            if (!consumer.isServerRequestValidation()) {
                return true;
            }
            List<MediaType> consumes = consumer.getConsumes();
            if (!consumes.isEmpty() && !consumes(consumes)) {
                if (consumable == null) {
                    consumable = new LinkedHashSet<>();
                }
                consumes.forEach(m -> consumable.add(m.toString()));
                return false;
            }
            List<MediaType> produces = consumer.getProduces();
            if (!produces.isEmpty() && !produces(produces)) {
                if (producible == null) {
                    producible = new LinkedHashSet<>();
                }
                produces.forEach(m -> producible.add(m.toString()));
                return false;
            }
            return true;
        }

        private boolean consumes(List<MediaType> consumes) {
            if (!contentTypeRead) {
                contentType = request.getContentType().orElse(null);
                contentTypeRead = true;
            }
            if (contentType == null) {
                // a body without a type is not one of the consumed types
                return !hasBody(request);
            }
            for (MediaType type : consumes) {
                // the parameters that the route declares, such as a charset, must be those of the content
                if (inRange(contentType, type)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * @return Whether the request has a body: the length the server expects when it knows it, otherwise
         * what the headers say, and an HTTP/2 request, whose body needs neither {@code Content-Length} nor
         * {@code Transfer-Encoding}, may have one
         */
        private static boolean hasBody(HttpRequest<?> request) {
            if (request instanceof ServerHttpRequest<?> serverRequest) {
                OptionalLong length = serverRequest.byteBody().expectedLength();
                if (length.isPresent()) {
                    return length.getAsLong() > 0;
                }
            }
            return request.getContentLength() > 0
                || request.getHeaders().contains(HttpHeaders.TRANSFER_ENCODING)
                || request.getHttpVersion() == HttpVersion.HTTP_2_0;
        }

        private boolean produces(List<MediaType> produces) {
            if (accept == null) {
                accept = request.accept();
            }
            if (accept.isEmpty()) {
                return true;
            }
            for (MediaType type : produces) {
                if (isAcceptable(type, accept)) {
                    return true;
                }
            }
            return false;
        }

        void reject() {
            if (!pathMatched) {
                return;
            }
            // a consumer that accepts the method and consumes the request refuses it only for what it produces
            if (producible != null) {
                throw new NotAcceptableException(accept == null ? List.of() : accept.stream().map(MediaType::toString).toList(),
                    new ArrayList<>(producible));
            }
            if (consumable != null) {
                throw new UnsupportedMediaException(String.valueOf(contentType), new ArrayList<>(consumable));
            }
            throw new NotAllowedException(method, request.getUri(), allowed == null ? Set.of() : allowed);
        }
    }

    /**
     * A snapshot of the registered consumers, replaced as a whole when a consumer is registered or removed,
     * so the requests always see a sorted list.
     *
     * @param all     Every consumer, most specific path first
     * @param statics The consumers of static paths, by path
     * @param dynamic The consumers of paths with placeholders or prefix paths, most specific path first
     */
    private record Routes(List<MicronautPlatformHttpConsumer> all,
                          Map<String, List<MicronautPlatformHttpConsumer>> statics,
                          List<MicronautPlatformHttpConsumer> dynamic) {

        static final Routes EMPTY = new Routes(List.of(), Map.of(), List.of());

        static Routes of(List<MicronautPlatformHttpConsumer> consumers) {
            List<MicronautPlatformHttpConsumer> sorted = new ArrayList<>(consumers);
            sorted.sort(BY_SPECIFICITY);
            Map<String, List<MicronautPlatformHttpConsumer>> statics = new HashMap<>();
            List<MicronautPlatformHttpConsumer> dynamic = new ArrayList<>();
            for (MicronautPlatformHttpConsumer consumer : sorted) {
                PlatformHttpPath path = consumer.getHttpPath();
                if (path.isStatic()) {
                    statics.computeIfAbsent(path.path(), k -> new ArrayList<>()).add(consumer);
                } else {
                    dynamic.add(consumer);
                }
            }
            statics.replaceAll((k, v) -> List.copyOf(v));
            return new Routes(List.copyOf(sorted), Map.copyOf(statics), List.copyOf(dynamic));
        }
    }

    /**
     * A consumer selected for a request.
     *
     * @param consumer       The consumer
     * @param pathParameters The values of the placeholders of the consumer path
     */
    record Dispatch(MicronautPlatformHttpConsumer consumer, Map<String, String> pathParameters) {
    }

    /**
     * How specific a media range is: ranked by how much of the type it names, {@code *}{@code /*}, then a range of
     * subtypes such as {@code text/*}, then a type, and at each of these by the number of its parameters, so that
     * {@code text/*;format=fixed} is more specific than {@code text/*}, and {@code text/plain;format=flowed} than
     * {@code text/plain}.
     *
     * @param named          {@code 0} for {@code *}{@code /*}, {@code 1} for a range of subtypes, {@code 2} for a type
     * @param parameterCount The number of parameters of the range
     */
    private record Specificity(int named, int parameterCount) implements Comparable<Specificity> {

        static Specificity of(MediaType range) {
            int named;
            if (WILDCARD.equals(range.getType())) {
                named = 0;
            } else if (WILDCARD.equals(range.getSubtype())) {
                named = 1;
            } else {
                named = 2;
            }
            return new Specificity(named, parameters(range).size());
        }

        @Override
        public int compareTo(Specificity other) {
            int byName = Integer.compare(named, other.named);
            return byName == 0 ? Integer.compare(parameterCount, other.parameterCount) : byName;
        }
    }
}
