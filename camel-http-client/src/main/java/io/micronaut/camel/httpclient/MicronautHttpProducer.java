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

import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.apache.camel.AsyncCallback;
import org.apache.camel.Exchange;
import org.apache.camel.InvalidPayloadException;
import org.apache.camel.Message;
import org.apache.camel.spi.HeaderFilterStrategy;
import org.apache.camel.support.DefaultAsyncProducer;
import org.apache.camel.support.ObjectHelper;
import org.jspecify.annotations.Nullable;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Sends the message as an HTTP request with the Micronaut HTTP client, and maps the response to the message:
 * the body as a byte array, the status to the {@code CamelHttpResponseCode} header and the headers of the
 * response to message headers.
 *
 * <p>The exchange continues on the blocking executor of Micronaut, not on the I/O thread of the HTTP client,
 * with the {@link PropagatedContext} of the thread that sent the request.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class MicronautHttpProducer extends DefaultAsyncProducer {

    private static final Argument<byte[]> BYTES = Argument.of(byte[].class);

    /**
     * The headers with the credentials of the caller, in lower case.
     */
    private static final Set<String> CREDENTIAL_HEADERS = Set.of("authorization", "cookie");

    private static final String CONNECTION = "Connection";

    MicronautHttpProducer(MicronautHttpEndpoint endpoint) {
        super(endpoint);
    }

    @Override
    public MicronautHttpEndpoint getEndpoint() {
        return (MicronautHttpEndpoint) super.getEndpoint();
    }

    @Override
    public boolean process(Exchange exchange, AsyncCallback callback) {
        MutableHttpRequest<?> request;
        CompletionStage<HttpResponse<byte[]>> response;
        try {
            request = createRequest(exchange);
            response = getEndpoint().client().toAsync().exchange(request, BYTES, BYTES);
        } catch (Exception e) {
            exchange.setException(e);
            callback.done(true);
            return true;
        }
        PropagatedContext context = PropagatedContext.getOrEmpty();
        Executor executor = getEndpoint().getComponent().continuationExecutor();
        response.whenComplete((result, error) -> {
            try {
                executor.execute(() -> complete(exchange, callback, request, context, result, error));
            } catch (RejectedExecutionException e) {
                // the exchange fails rather than continuing its route on the I/O thread of the HTTP client, and its
                // error handler, which may run on this thread, has the context of the caller as well
                try (PropagatedContext.Scope ignored = context.propagate()) {
                    exchange.setException(new RejectedExecutionException(
                        "The executor that continues the exchanges once their responses are received rejected the exchange", e));
                    callback.done(false);
                }
            }
        });
        return false;
    }

    private void complete(Exchange exchange, AsyncCallback callback, HttpRequest<?> request, PropagatedContext context,
                          @Nullable HttpResponse<byte[]> result, @Nullable Throwable error) {
        try (PropagatedContext.Scope ignored = context.propagate()) {
            try {
                if (error != null) {
                    Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                    if (cause instanceof HttpClientResponseException e) {
                        readResponse(exchange, request, e.getResponse());
                    } else {
                        exchange.setException(cause);
                    }
                } else {
                    readResponse(exchange, request, Objects.requireNonNull(result, "response"));
                }
            } catch (Exception e) {
                exchange.setException(e);
            } finally {
                callback.done(false);
            }
        }
    }

    private MutableHttpRequest<?> createRequest(Exchange exchange) throws InvalidPayloadException {
        Message message = exchange.getMessage();
        MicronautHttpEndpoint endpoint = getEndpoint();
        String methodName = methodName(message);
        HttpMethod method = HttpMethod.parse(methodName.toUpperCase(Locale.ROOT));
        String query = message.getHeader(Exchange.HTTP_QUERY, String.class);
        if (query == null) {
            query = endpoint.getQuery();
        }
        String uri = RequestUris.requestUri(endpoint.getPath(), message.getHeader(Exchange.HTTP_PATH, String.class), query);
        // an extension method, such as PROPFIND, is sent with its own name
        MutableHttpRequest<Object> request = method == HttpMethod.CUSTOM
            ? HttpRequest.create(method, uri, methodName)
            : HttpRequest.create(method, uri);
        addHeaders(request, exchange);
        // the body of a GET or HEAD request is not converted, nor sent
        if (message.getBody() != null && request.getMethod().permitsRequestBody()) {
            byte[] body = message.getMandatoryBody(byte[].class);
            String contentType = message.getHeader(Exchange.CONTENT_TYPE, String.class);
            if (contentType != null) {
                request.contentType(contentType);
            }
            request.body(body);
        }
        return request;
    }

    /**
     * @param message The message
     * @return The method of the header, else of the endpoint, else the one that suits the body
     */
    private String methodName(Message message) {
        String methodName = message.getHeader(Exchange.HTTP_METHOD, String.class);
        if (methodName == null || methodName.isBlank()) {
            methodName = getEndpoint().getHttpMethod();
        }
        if (methodName == null || methodName.isBlank()) {
            return message.getBody() == null ? "GET" : "POST";
        }
        return methodName.trim();
    }

    /**
     * Adds the headers of the message that are sent to the service.
     *
     * @param request  The request
     * @param exchange The exchange
     */
    private void addHeaders(MutableHttpRequest<?> request, Exchange exchange) {
        Map<String, Object> headers = exchange.getMessage().getHeaders();
        HeaderFilterStrategy filter = getEndpoint().getHeaderFilterStrategy();
        HopByHopHeaders hopByHop = HopByHopHeaders.of(values(exchange.getMessage().getHeader(CONNECTION)));
        boolean forwardCredentials = getEndpoint().isForwardCredentialHeaders();
        for (Map.Entry<String, Object> header : headers.entrySet()) {
            String name = header.getKey();
            boolean credentials = CREDENTIAL_HEADERS.contains(name.toLowerCase(Locale.ROOT));
            if (!hopByHop.contains(name) && (forwardCredentials || !credentials)) {
                Iterator<?> values = ObjectHelper.createIterator(header.getValue(), null, true);
                while (values.hasNext()) {
                    Object value = values.next();
                    if (value != null && !filter.applyFilterToCamelHeaders(name, value, exchange)) {
                        addHeader(request, exchange, name, value);
                    }
                }
            }
        }
    }

    private static void addHeader(MutableHttpRequest<?> request, Exchange exchange, String name, Object value) {
        String text = exchange.getContext().getTypeConverter().convertTo(String.class, exchange, value);
        if (text != null) {
            request.getHeaders().add(name, text);
        }
    }

    private void readResponse(Exchange exchange, HttpRequest<?> request, HttpResponse<?> response) {
        int status = response.code();
        HopByHopHeaders hopByHop = HopByHopHeaders.of(response.getHeaders().getAll(CONNECTION));
        Map<String, List<String>> headers = new LinkedHashMap<>();
        response.getHeaders().forEach((name, values) -> {
            if (!hopByHop.contains(name)) {
                headers.put(name, values);
            }
        });
        byte[] body = response.getBody(byte[].class).orElse(null);
        if (status >= 300 && getEndpoint().isThrowExceptionOnFailure()) {
            String text = body == null ? null : new String(body, charset(response));
            exchange.setException(new MicronautHttpOperationFailedException(
                getEndpoint().getClientId() + request.getUri(), status, response.reason(), text, headers));
            return;
        }
        Message message = exchange.getMessage();
        HeaderFilterStrategy filter = getEndpoint().getHeaderFilterStrategy();
        headers.forEach((name, values) -> {
            Object value = values.size() == 1 ? values.get(0) : values;
            if (!filter.applyFilterToExternalHeaders(name, value, exchange)) {
                message.setHeader(name, value);
            }
        });
        message.setHeader(Exchange.HTTP_RESPONSE_CODE, status);
        message.setHeader(Exchange.HTTP_RESPONSE_TEXT, response.reason());
        // the content type of the request does not describe the response
        response.getContentType().ifPresentOrElse(
            type -> message.setHeader(Exchange.CONTENT_TYPE, type.toString()),
            () -> message.removeHeader(Exchange.CONTENT_TYPE));
        message.setBody(body);
    }

    /**
     * @param response The response
     * @return The charset of the content type of the response, UTF-8 when it has none, or an unknown one
     */
    private static Charset charset(HttpResponse<?> response) {
        try {
            return response.getContentType().flatMap(MediaType::getCharset).orElse(StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            return StandardCharsets.UTF_8;
        }
    }

    private static List<Object> values(@Nullable Object header) {
        List<Object> values = new ArrayList<>();
        if (header != null) {
            ObjectHelper.createIterator(header, null, true).forEachRemaining(values::add);
        }
        return values;
    }

    @Override
    public String toString() {
        return "MicronautHttpProducer[" + getEndpoint().getClientId() + getEndpoint().getPath() + "]";
    }
}
