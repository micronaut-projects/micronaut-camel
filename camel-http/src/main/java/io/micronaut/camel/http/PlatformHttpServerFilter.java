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
import io.micronaut.core.order.Ordered;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.CloseableAvailableByteBody;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.filter.ServerFilterPhase;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.exceptions.NotAllowedException;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.web.router.RouteAttributes;
import io.micronaut.web.router.Router;
import jakarta.inject.Named;
import org.apache.camel.util.IOHelper;
import org.jspecify.annotations.Nullable;

import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.io.InputStream;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Dispatches the requests that no Micronaut route matches to the platform-http consumers.
 *
 * <p>The filter runs after every other server filter, so filters such as security apply to Camel routes
 * as they do to controllers, and it lets a matching Micronaut route handle the request. The request body
 * is read without blocking, then Camel processes the exchange on the blocking executor.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
@ServerFilter(ServerFilter.MATCH_ALL_PATTERN)
final class PlatformHttpServerFilter implements Ordered {

    private final MicronautPlatformHttpEngine engine;
    private final Executor executor;
    private final String contextPath;
    private final Router router;

    /**
     * @param engine        The engine
     * @param executor      The executor that runs Camel
     * @param configuration The server configuration, for its context path
     * @param router        The Micronaut router, for the methods its routes serve on a path
     */
    PlatformHttpServerFilter(MicronautPlatformHttpEngine engine,
                             @Named(TaskExecutors.BLOCKING) Executor executor,
                             HttpServerConfiguration configuration,
                             Router router) {
        this.engine = engine;
        this.executor = executor;
        this.router = router;
        String path = configuration.getContextPath();
        this.contextPath = path == null || "/".equals(path) ? "" : stripTrailingSlash(path);
    }

    @Override
    public int getOrder() {
        return ServerFilterPhase.LAST.order();
    }

    /**
     * @param request The request
     * @return The response of a Camel route, or {@code null} to continue with Micronaut
     */
    @RequestFilter
    @Nullable CompletableFuture<@Nullable MutableHttpResponse<?>> dispatch(HttpRequest<?> request) {
        if (!engine.hasConsumers() || RouteAttributes.getRouteMatch(request).isPresent()) {
            return null;
        }
        String path = applicationPath(request);
        if (path == null) {
            return null;
        }
        MicronautPlatformHttpEngine.Dispatch dispatch;
        try {
            dispatch = engine.resolve(request, path);
        } catch (NotAllowedException e) {
            return notAllowed(request, e);
        } catch (HttpStatusException e) {
            return CompletableFuture.failedFuture(e);
        }
        if (dispatch == null) {
            return null;
        }
        MicronautPlatformHttpConsumer consumer = dispatch.consumer();
        PropagatedContext propagatedContext = PropagatedContext.getOrEmpty();
        long start = System.nanoTime();
        CompletableFuture<@Nullable Object> body = readBody(request, consumer.isUseStreaming());
        CompletableFuture<@Nullable MutableHttpResponse<?>> response = new CompletableFuture<>();
        body.whenComplete((read, error) -> {
            if (error != null) {
                response.completeExceptionally(error);
                return;
            }
            try {
                // the future of the task also completes when the route fails with an error
                CompletableFuture.supplyAsync(() -> handle(dispatch, request, path, read, propagatedContext, start), executor)
                    .thenCompose(Function.identity())
                    .whenComplete((result, failure) -> complete(response, result, failure));
            } catch (RejectedExecutionException e) {
                if (read instanceof InputStream stream) {
                    IOHelper.close(stream);
                }
                response.completeExceptionally(e);
            }
        });
        long timeout = consumer.getRequestTimeout();
        if (timeout > 0) {
            // also covers reading the request body
            return response.completeOnTimeout(HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE), timeout, TimeUnit.MILLISECONDS);
        }
        return response;
    }

    /**
     * Answers a request to the path of Camel routes that do not serve its method.
     *
     * @param request  The request
     * @param rejected Why the Camel routes refuse it
     * @return The response, or {@code null} to let Micronaut answer, as one of its routes serves the method
     */
    private @Nullable CompletableFuture<@Nullable MutableHttpResponse<?>> notAllowed(HttpRequest<?> request, NotAllowedException rejected) {
        // the methods of the path are those of the Camel routes and of the Micronaut routes
        Set<String> micronaut = new TreeSet<>();
        router.findAny(request).forEach(match -> micronaut.add(match.getRouteInfo().getHttpMethodName()));
        if (micronaut.contains(request.getMethodName())) {
            // a Micronaut route serves the method, but not this request, such as for its Accept header: Micronaut answers
            return null;
        }
        Set<String> allowed = new TreeSet<>(rejected.getAllowedMethods());
        allowed.addAll(micronaut);
        if (isPreflight(request)) {
            // a CORS preflight request is answered with the methods of the path, as Micronaut does for its routes
            allowed.add(HttpMethod.OPTIONS.name());
            return CompletableFuture.completedFuture(HttpResponse.ok().header(HttpHeaders.ALLOW, String.join(",", allowed)));
        }
        return CompletableFuture.failedFuture(new NotAllowedException(rejected.getRequestMethod(), rejected.getUri(), allowed));
    }

    private CompletableFuture<MutableHttpResponse<?>> handle(MicronautPlatformHttpEngine.Dispatch dispatch, HttpRequest<?> request,
                                                             String path, @Nullable Object body,
                                                             PropagatedContext propagatedContext, long start) {
        try (PropagatedContext.Scope _ = propagatedContext.propagate()) {
            return dispatch.consumer().handle(request, path, dispatch.pathParameters(), body, executor, start);
        }
    }

    private static void complete(CompletableFuture<@Nullable MutableHttpResponse<?>> response,
                                 @Nullable MutableHttpResponse<?> result, @Nullable Throwable failure) {
        if (failure != null) {
            // the failure of the route, not the wrapper of the futures that ran it
            response.completeExceptionally(failure instanceof CompletionException wrapped && wrapped.getCause() != null
                ? wrapped.getCause()
                : failure);
        } else if (!response.complete(result) && result != null) {
            // timed out meanwhile: release a streamed response body
            discard(result);
        }
    }

    private static void discard(MutableHttpResponse<?> response) {
        if (response.getBody().orElse(null) instanceof InputStream stream) {
            IOHelper.close(stream);
        }
    }

    private static boolean isPreflight(HttpRequest<?> request) {
        HttpHeaders headers = request.getHeaders();
        return request.getMethod() == HttpMethod.OPTIONS
            && headers.contains(HttpHeaders.ORIGIN)
            && headers.contains(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD);
    }

    private @Nullable String applicationPath(HttpRequest<?> request) {
        String path = request.getUri().getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        if (contextPath.isEmpty()) {
            return path;
        }
        if (path.equals(contextPath)) {
            return "/";
        }
        if (path.startsWith(contextPath + "/")) {
            return path.substring(contextPath.length());
        }
        return null;
    }

    private static CompletableFuture<@Nullable Object> readBody(HttpRequest<?> request, boolean streaming) {
        if (!(request instanceof ServerHttpRequest<?> serverRequest)) {
            return CompletableFuture.completedFuture(request.getBody(byte[].class).orElse(null));
        }
        ByteBody body = serverRequest.byteBody();
        OptionalLong length = body.expectedLength();
        if (length.isPresent() && length.getAsLong() == 0) {
            return CompletableFuture.completedFuture(null);
        }
        if (streaming) {
            return CompletableFuture.completedFuture(body.split(ByteBody.SplitBackpressureMode.FASTEST).toInputStream());
        }
        return body.split(ByteBody.SplitBackpressureMode.FASTEST).buffer().thenApply(buffered -> {
            try (CloseableAvailableByteBody available = buffered) {
                byte[] bytes = available.toByteArray();
                return bytes.length == 0 ? null : bytes;
            }
        });
    }

    private static String stripTrailingSlash(String path) {
        String result = path.startsWith("/") ? path : "/" + path;
        while (result.length() > 1 && result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
