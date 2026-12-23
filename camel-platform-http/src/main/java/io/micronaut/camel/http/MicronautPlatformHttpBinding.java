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
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpParameters;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.cookie.SameSite;
import io.micronaut.http.exceptions.HttpStatusException;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePropertyKey;
import org.apache.camel.Message;
import org.apache.camel.NoTypeConversionAvailableException;
import org.apache.camel.TypeConverter;
import org.apache.camel.component.platform.http.PlatformHttpEndpoint;
import org.apache.camel.component.platform.http.cookie.CookieConfiguration;
import org.apache.camel.component.platform.http.cookie.CookieHandler;
import org.apache.camel.spi.HeaderFilterStrategy;
import org.apache.camel.support.ExceptionHelper;
import org.apache.camel.support.ExchangeHelper;
import org.apache.camel.support.MessageHelper;
import org.apache.camel.support.ObjectHelper;
import org.apache.camel.support.http.HttpUtil;
import org.apache.camel.util.IOHelper;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.apache.camel.util.CollectionHelper.appendEntry;

/**
 * Maps a Micronaut request to a Camel message, and the Camel message back to a Micronaut response, as
 * the other platform-http engines do.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class MicronautPlatformHttpBinding {

    private static final Logger LOG = LoggerFactory.getLogger(MicronautPlatformHttpBinding.class);
    private static final String CONTENT_TYPE_ON_EXCEPTION = "text/plain; charset=utf-8";
    private static final String BASIC = "Basic";
    private static final String COOKIES_TO_ADD = MicronautPlatformHttpBinding.class.getName() + ".cookies";
    private static final Set<String> BODILESS_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
    // request headers that never belong in a response, even when a route sets them
    private static final Set<String> NEVER_RETURNED = caseInsensitive(Set.of(
        HttpHeaders.COOKIE, HttpHeaders.AUTHORIZATION, HttpHeaders.PROXY_AUTHORIZATION, HttpHeaders.HOST,
        HttpHeaders.ORIGIN, HttpHeaders.REFERER));

    private final PlatformHttpEndpoint endpoint;
    private final Set<String> pathVariables;

    /**
     * @param endpoint The endpoint
     * @param httpPath The path of the consumer
     */
    MicronautPlatformHttpBinding(PlatformHttpEndpoint endpoint, PlatformHttpPath httpPath) {
        this.endpoint = endpoint;
        this.pathVariables = caseInsensitive(httpPath.variables());
    }

    /**
     * Populates the message of a new exchange from the request.
     *
     * @param exchange       The exchange
     * @param request        The request
     * @param path           The request path without the server context path
     * @param pathParameters The values of the placeholders of the consumer path
     * @param body           The request body: a byte array, an input stream or {@code null}
     * @return What the response must know of the request
     * @throws HttpStatusException with status {@code 400} if a query or form parameter is not validly
     *                             percent-encoded
     */
    RequestData readRequest(Exchange exchange, HttpRequest<?> request, String path,
                            Map<String, String> pathParameters, @Nullable Object body) {
        Message message = exchange.getIn();
        Map<String, Object> headers = message.getHeaders();
        HeaderFilterStrategy filter = endpoint.getHeaderFilterStrategy();
        Set<String> headerNames = caseInsensitive(Set.of());
        Set<String> parameterNames = caseInsensitive(Set.of());

        readHeaders(exchange, request.getHeaders(), headers, headerNames);
        readParameters(exchange, request, headers, parameterNames);
        // a path parameter wins over a query parameter or header of the same name, if the strategy lets it in
        pathParameters.forEach((name, value) -> {
            if (!filter.applyFilterToExternalHeaders(name, value, exchange)) {
                headers.put(name, value);
            }
        });
        Charset charset = readRequestLine(exchange, request, path, headers);
        if (endpoint.isUseCookieHandler()) {
            exchange.setProperty(Exchange.COOKIE_HANDLER, new MicronautCookieHandler(request, exchange));
        }

        if (body instanceof byte[] bytes && isFormUrlEncoded(request)) {
            readForm(exchange, message, bytes, charset, parameterNames);
        } else {
            message.setBody(body);
        }
        return new RequestData(request.getMethodName(), snapshot(headers, headerNames), snapshot(headers, parameterNames),
            headers.get(Exchange.CONTENT_TYPE));
    }

    /**
     * Copies the request headers that the header filter strategy lets in to the message headers.
     */
    private void readHeaders(Exchange exchange, HttpHeaders requestHeaders, Map<String, Object> headers, Set<String> names) {
        HeaderFilterStrategy filter = endpoint.getHeaderFilterStrategy();
        for (String name : requestHeaders.names()) {
            for (String value : requestHeaders.getAll(name)) {
                if (!filter.applyFilterToExternalHeaders(name, value, exchange)) {
                    appendEntry(headers, name, value);
                    names.add(name);
                }
            }
        }
        String authorization = requestHeaders.get(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.trim().startsWith(BASIC)
            && !filter.applyFilterToExternalHeaders(Exchange.AUTHENTICATION, BASIC, exchange)) {
            appendEntry(headers, Exchange.AUTHENTICATION, BASIC);
        }
    }

    /**
     * Copies the query parameters that the header filter strategy lets in to the message headers.
     *
     * @throws HttpStatusException with status {@code 400} if a parameter is not validly percent-encoded
     */
    private void readParameters(Exchange exchange, HttpRequest<?> request, Map<String, Object> headers, Set<String> names) {
        HeaderFilterStrategy filter = endpoint.getHeaderFilterStrategy();
        try {
            HttpParameters parameters = request.getParameters();
            for (String name : parameters.names()) {
                for (String value : parameters.getAll(name)) {
                    if (!filter.applyFilterToExternalHeaders(name, value, exchange)) {
                        appendEntry(headers, name, value);
                        names.add(name);
                    }
                }
            }
        } catch (IllegalArgumentException _) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Malformed query string");
        }
    }

    /**
     * Sets the headers of Camel's HTTP components that describe the request: its method, path, URI, query,
     * content type and charset, the request itself and the addresses of the connection.
     *
     * @return The charset of the request body, if it has one
     */
    private static @Nullable Charset readRequestLine(Exchange exchange, HttpRequest<?> request, String path,
                                                     Map<String, Object> headers) {
        URI uri = request.getUri();
        String rawQuery = uri.getRawQuery();
        headers.put(Exchange.HTTP_METHOD, request.getMethodName());
        headers.put(Exchange.HTTP_PATH, path);
        headers.put(Exchange.HTTP_URI, uri.getRawPath());
        headers.put(Exchange.HTTP_URL, absoluteUrl(request, uri));
        headers.put(Exchange.HTTP_QUERY, rawQuery);
        headers.put(Exchange.HTTP_RAW_QUERY, rawQuery);
        request.getContentType().ifPresent(contentType ->
            headers.computeIfAbsent(Exchange.CONTENT_TYPE, k -> contentType.toString()));
        Charset charset = request.getContentType().flatMap(MediaType::getCharset).orElse(null);
        if (charset != null) {
            exchange.setProperty(ExchangePropertyKey.CHARSET_NAME, charset.name());
            headers.put(Exchange.HTTP_CHARACTER_ENCODING, charset.name());
        }
        headers.put(MicronautPlatformHttpConstants.HTTP_REQUEST, request);
        headers.put(MicronautPlatformHttpConstants.REMOTE_ADDRESS, request.getRemoteAddress());
        headers.put(MicronautPlatformHttpConstants.LOCAL_ADDRESS, request.getServerAddress());
        return charset;
    }

    /**
     * Creates the response from the message of a processed exchange.
     *
     * <p>The headers of the request, and its query and form parameters, are message headers. They are not
     * written back to the response while the route leaves them as they are: the request headers only with
     * {@code returnHttpRequestHeaders=true}, the parameters never. The headers {@code Cookie},
     * {@code Authorization}, {@code Proxy-Authorization}, {@code Host}, {@code Origin} and {@code Referer}
     * are never written, and a header whose name is not an RFC 9110 token, or whose value contains a
     * control character such as CR or LF, is dropped.</p>
     *
     * <p>The {@code Content-Type} of the response is the one the route sets, if it is a valid media type. The
     * content type of the request is not returned: without one, a {@link String} body is
     * {@code text/plain} and any other body {@code application/octet-stream}.</p>
     *
     * <p>A response to a {@code HEAD} request, and a {@code 1xx}, {@code 204}, {@code 205} or
     * {@code 304} response, has no body. With {@code useStreaming=true}, an {@link InputStream} body is
     * the body of the response, to be streamed, instead of being read into memory.</p>
     *
     * @param exchange The exchange
     * @param request  What the response must know of the request
     * @return The response
     * @throws IOException if the body cannot be read
     * @throws NoTypeConversionAvailableException if the body cannot be converted to bytes
     */
    MutableHttpResponse<Object> writeResponse(Exchange exchange, RequestData request)
        throws IOException, NoTypeConversionAvailableException {
        Message message = exchange.getMessage();
        Exception exception = exchange.getException();
        Object body;
        if (exception != null) {
            // do not include the stacktrace unless asked to
            body = endpoint.isMuteException() ? null : ExceptionHelper.stackTraceToString(exception);
            message.setHeader(Exchange.CONTENT_TYPE, CONTENT_TYPE_ON_EXCEPTION);
        } else {
            body = message.getBody();
        }
        int code = HttpUtil.determineResponseCode(exchange, body);
        MutableHttpResponse<Object> response = HttpResponse.status(code, reason(code));
        writeHeaders(exchange, message, request, response);
        String contentType = responseContentType(message, request);
        if (contentType == null && body != null) {
            // Micronaut would otherwise describe the body as JSON
            contentType = body instanceof String
                ? MediaType.TEXT_PLAIN + ";charset=" + ExchangeHelper.getCharsetName(exchange, true)
                : MediaType.APPLICATION_OCTET_STREAM;
        }
        if (contentType != null) {
            response.contentType(contentType);
        }
        @SuppressWarnings("unchecked")
        List<Cookie> cookies = exchange.getProperty(COOKIES_TO_ADD, List.class);
        if (cookies != null) {
            cookies.forEach(response::cookie);
        }
        if (body != null) {
            writeBody(exchange, request, code, body, exception == null, charset(contentType), response);
        }
        return response;
    }

    /**
     * Copies the message headers to the response, but for the request data that must not be returned.
     */
    private void writeHeaders(Exchange exchange, Message message, RequestData request, MutableHttpResponse<Object> response) {
        HeaderFilterStrategy filter = endpoint.getHeaderFilterStrategy();
        TypeConverter typeConverter = exchange.getContext().getTypeConverter();
        boolean returnRequestHeaders = endpoint.isReturnHttpRequestHeaders();
        for (Map.Entry<String, Object> entry : message.getHeaders().entrySet()) {
            String name = entry.getKey();
            Object value = entry.getValue();
            // the path parameters are request data that must not leak back to the caller
            if (pathVariables.contains(name) || isFramingHeader(name) || NEVER_RETURNED.contains(name)
                || request.isParameter(name, value) || (!returnRequestHeaders && request.isHeader(name, value))) {
                continue;
            }
            Iterator<?> values = ObjectHelper.createIterator(value, null, true);
            HttpUtil.applyHeader(filter, exchange, values, typeConverter, name, (all, first) -> {
                if (all != null) {
                    all.forEach(v -> addHeader(response, name, v));
                } else if (first != null) {
                    addHeader(response, name, first);
                }
            });
        }
    }

    /**
     * Sets the body of the response, unless the response has none, such as for a {@code HEAD} request.
     *
     * @param streamable Whether an {@link InputStream} body may be streamed: not the stack trace of a failure
     * @param charset    The charset of the response content type, if it has one, to encode a text body
     */
    private void writeBody(Exchange exchange, RequestData request, int code, Object body, boolean streamable,
                           @Nullable String charset, MutableHttpResponse<Object> response) throws IOException, NoTypeConversionAvailableException {
        if (!mayHaveBody(request.method(), code)) {
            if (body instanceof InputStream stream) {
                IOHelper.close(stream);
            }
            return;
        }
        if (body instanceof InputStream stream && endpoint.isUseStreaming() && streamable) {
            response.body(stream);
            return;
        }
        byte[] bytes = toBytes(exchange, body, charset);
        if (bytes != null) {
            response.body(bytes);
        }
    }

    /**
     * @return The name of the charset of a content type, if it has a charset that Java supports
     */
    private static @Nullable String charset(@Nullable String contentType) {
        if (contentType == null) {
            return null;
        }
        try {
            return MediaType.of(contentType).getCharset().map(Charset::name).orElse(null);
        } catch (IllegalArgumentException _) {
            // not a media type, or an unknown charset
            return null;
        }
    }

    /**
     * @return The content type the route set, if it is a valid media type. The content type of the
     * request, which the message has as long as the route does not change it, describes the request
     * only: a route that returns the request body would otherwise answer with the type the caller
     * chose, such as {@code text/html}.
     */
    private static @Nullable String responseContentType(Message message, RequestData request) {
        Object value = message.getHeader(Exchange.CONTENT_TYPE);
        if (value == null || value == request.contentType()) {
            return null;
        }
        String contentType = MessageHelper.getContentType(message);
        if (contentType == null || !isFieldValue(contentType)) {
            return null;
        }
        try {
            return MediaType.of(contentType).toString();
        } catch (IllegalArgumentException _) {
            LOG.debug("Dropping the response content type {}: not a media type", contentType);
            return null;
        }
    }

    private static boolean mayHaveBody(String method, int code) {
        return !"HEAD".equals(method) && code >= 200 && code != 204 && code != 205 && code != 304;
    }

    private static void addHeader(MutableHttpResponse<?> response, String name, String value) {
        if (isToken(name) && isFieldValue(value)) {
            response.getHeaders().add(name, value);
        } else {
            LOG.debug("Dropping the response header {}: invalid name or value", name);
        }
    }

    /**
     * @return Whether the name is a token (RFC 9110, section 5.6.2)
     */
    static boolean isToken(String name) {
        if (name.isEmpty()) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean valid = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
            if (!valid) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return Whether the value is a field value without control characters other than horizontal tab
     * (RFC 9110, section 5.5), so it cannot split the response
     */
    static boolean isFieldValue(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < 0x20 && c != '\t') || c == 0x7F || c > 0xFF) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Object> snapshot(Map<String, Object> headers, Set<String> names) {
        if (names.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String name : names) {
            Object value = headers.get(name);
            if (value != null) {
                values.put(name, value);
            }
        }
        return values;
    }

    private static Set<String> caseInsensitive(Collection<String> names) {
        Set<String> set = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        set.addAll(names);
        return set;
    }

    private static byte @Nullable [] toBytes(Exchange exchange, @Nullable Object body, @Nullable String charset)
        throws IOException, NoTypeConversionAvailableException {
        if (body == null) {
            return null;
        }
        if (body instanceof byte[] bytes) {
            return bytes;
        }
        if (body instanceof String string) {
            // the charset the response declares, else that of the exchange
            return string.getBytes(charset != null ? charset : ExchangeHelper.getCharsetName(exchange, true));
        }
        if (body instanceof ByteBuffer buffer) {
            byte[] bytes = new byte[buffer.remaining()];
            buffer.duplicate().get(bytes);
            return bytes;
        }
        if (body instanceof InputStream stream) {
            // read now: the stream may be closed once the exchange is done
            try (stream) {
                return stream.readAllBytes();
            }
        }
        TypeConverter typeConverter = exchange.getContext().getTypeConverter();
        byte[] bytes = typeConverter.tryConvertTo(byte[].class, exchange, body);
        if (bytes != null) {
            return bytes;
        }
        try (InputStream stream = typeConverter.mandatoryConvertTo(InputStream.class, exchange, body)) {
            return stream.readAllBytes();
        }
    }

    private void readForm(Exchange exchange, Message message, byte[] bytes, @Nullable Charset charset,
                          Set<String> parameterNames) {
        Charset formCharset = charset != null ? charset : StandardCharsets.UTF_8;
        String form = new String(bytes, formCharset);
        HeaderFilterStrategy filter = endpoint.getHeaderFilterStrategy();
        Map<String, Object> values = new LinkedHashMap<>();
        for (String pair : form.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int separator = pair.indexOf('=');
            String name = decodeFormComponent(separator < 0 ? pair : pair.substring(0, separator), formCharset);
            String value = separator < 0 ? "" : decodeFormComponent(pair.substring(separator + 1), formCharset);
            if (!filter.applyFilterToExternalHeaders(name, value, exchange)) {
                appendEntry(message.getHeaders(), name, value);
                parameterNames.add(name);
                appendEntry(values, name, value);
            }
        }
        if (endpoint.isPopulateBodyWithForm() && !values.isEmpty()) {
            message.setBody(values);
        } else {
            message.setBody(bytes);
        }
    }

    private static String decodeFormComponent(String component, Charset charset) {
        try {
            return URLDecoder.decode(component, charset);
        } catch (IllegalArgumentException _) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Malformed form body");
        }
    }

    private static boolean isFormUrlEncoded(HttpRequest<?> request) {
        return !BODILESS_METHODS.contains(request.getMethodName())
            && request.getContentType().map(MediaType.APPLICATION_FORM_URLENCODED_TYPE::matches).orElse(false);
    }

    private static boolean isFramingHeader(String name) {
        String lower = name.toLowerCase(Locale.ENGLISH);
        return "content-length".equals(lower) || "transfer-encoding".equals(lower) || "content-type".equals(lower);
    }

    private static String absoluteUrl(HttpRequest<?> request, URI uri) {
        String host = request.getHeaders().get(HttpHeaders.HOST);
        if (host == null || host.isBlank()) {
            InetSocketAddress server = request.getServerAddress();
            host = server.getHostString() + ":" + server.getPort();
        }
        return (request.isSecure() ? "https" : "http") + "://" + host + uri.getRawPath();
    }

    private static String reason(int code) {
        try {
            return HttpStatus.getDefaultReason(code);
        } catch (IllegalArgumentException _) {
            return String.valueOf(code);
        }
    }

    /**
     * The cookie handler of an exchange: reads the request cookies and adds cookies to the response.
     */
    private final class MicronautCookieHandler implements CookieHandler {

        private final HttpRequest<?> request;
        private final Exchange exchange;

        MicronautCookieHandler(HttpRequest<?> request, Exchange exchange) {
            this.request = request;
            this.exchange = exchange;
        }

        @Override
        public void addCookie(String name, String value) {
            Cookie cookie = configure(Cookie.of(name, value));
            Long maxAge = endpoint.getCookieConfiguration().getCookieMaxAge();
            if (maxAge != null) {
                cookie.maxAge(maxAge);
            }
            responseCookies().add(cookie);
        }

        @Override
        public @Nullable String removeCookie(String name) {
            // the removal must name the same cookie: its path and domain, with the same attributes
            responseCookies().add(configure(Cookie.of(name, "")).maxAge(0));
            return getCookieValue(name);
        }

        @Override
        public @Nullable String getCookieValue(String name) {
            return request.getCookies().findCookie(name).map(Cookie::getValue).orElse(null);
        }

        private Cookie configure(Cookie cookie) {
            CookieConfiguration configuration = endpoint.getCookieConfiguration();
            cookie.path(configuration.getCookiePath())
                .secure(configuration.isCookieSecure())
                .httpOnly(configuration.isCookieHttpOnly())
                .sameSite(SameSite.valueOf(configuration.getCookieSameSite().getValue()));
            if (configuration.getCookieDomain() != null) {
                cookie.domain(configuration.getCookieDomain());
            }
            return cookie;
        }

        @SuppressWarnings("unchecked")
        private List<Cookie> responseCookies() {
            List<Cookie> cookies = exchange.getProperty(COOKIES_TO_ADD, List.class);
            if (cookies == null) {
                cookies = new ArrayList<>();
                exchange.setProperty(COOKIES_TO_ADD, cookies);
            }
            return cookies;
        }
    }

    /**
     * What the response of an exchange must know of its request: the method, and the message headers that
     * came from request headers and from query or form parameters, with their values as the route received
     * them.
     *
     * @param method      The request method
     * @param headers     The values of the headers that came from request headers
     * @param parameters  The values of the headers that came from query or form parameters
     * @param contentType The {@code Content-Type} header of the message that came from the request, if any
     */
    record RequestData(String method, Map<String, Object> headers, Map<String, Object> parameters,
                       @Nullable Object contentType) {

        /**
         * @param name  A message header
         * @param value Its value
         * @return Whether the header is a request header the route left as it is
         */
        boolean isHeader(String name, @Nullable Object value) {
            return value != null && headers.get(name) == value;
        }

        /**
         * @param name  A message header
         * @param value Its value
         * @return Whether the header is a query or form parameter the route left as it is
         */
        boolean isParameter(String name, @Nullable Object value) {
            return value != null && parameters.get(name) == value;
        }
    }
}
