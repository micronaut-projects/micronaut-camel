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

import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePattern;
import org.apache.camel.Processor;
import org.apache.camel.Suspendable;
import org.apache.camel.component.platform.http.PlatformHttpEndpoint;
import org.apache.camel.component.platform.http.spi.Method;
import org.apache.camel.component.platform.http.spi.PlatformHttpConsumer;
import org.apache.camel.support.DefaultConsumer;
import org.apache.camel.support.SynchronizationAdapter;
import org.apache.camel.util.IOHelper;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * A {@code platform-http} consumer served by the Micronaut HTTP server.
 *
 * <p>The consumer serves requests once its route has started, and stops serving them when the route
 * stops. While the route is suspended, requests receive a {@code 503 Service Unavailable} response.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public final class MicronautPlatformHttpConsumer extends DefaultConsumer implements PlatformHttpConsumer, Suspendable {

    private static final Logger LOG = LoggerFactory.getLogger(MicronautPlatformHttpConsumer.class);

    private final MicronautPlatformHttpEngine engine;
    private final PlatformHttpPath httpPath;
    private final Set<Method> methods;
    private final Set<String> methodNames;
    private final List<MediaType> consumes;
    private final List<MediaType> produces;
    private final MicronautPlatformHttpBinding binding;

    /**
     * @param endpoint  The endpoint
     * @param processor The processor of the route
     * @param engine    The engine
     */
    MicronautPlatformHttpConsumer(PlatformHttpEndpoint endpoint, Processor processor, MicronautPlatformHttpEngine engine) {
        super(endpoint, processor);
        this.engine = engine;
        this.httpPath = PlatformHttpPath.of(endpoint.getPath(), endpoint.isMatchOnUriPrefix());
        this.methods = Method.parseList(endpoint.getHttpMethodRestrict());
        this.methodNames = methods.stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());
        List<MediaType> consumed = mediaTypes(endpoint.getConsumes());
        // */* consumes any content type, also none; in produces it stays, as a request may refuse every type
        this.consumes = consumed.stream().anyMatch(MicronautPlatformHttpConsumer::isAnyType) ? List.of() : consumed;
        this.produces = mediaTypes(endpoint.getProduces());
        this.binding = new MicronautPlatformHttpBinding(endpoint, httpPath);
    }

    @Override
    public PlatformHttpEndpoint getEndpoint() {
        return (PlatformHttpEndpoint) super.getEndpoint();
    }

    @Override
    protected void doStart() throws Exception {
        super.doStart();
        engine.register(this);
    }

    @Override
    protected void doStop() throws Exception {
        engine.unregister(this);
        super.doStop();
    }

    /**
     * Routes a request through Camel.
     *
     * <p>The consumer owns the body from then on: a streamed body is closed when the exchange is done, or
     * at once if the request is not routed. When the route completes asynchronously, the response is built
     * on the given executor, with the {@link PropagatedContext} of the caller. When the request times out,
     * the response is {@code 503 Service Unavailable} and the route is asked to stop routing the
     * exchange.</p>
     *
     * @param request        The request
     * @param path           The request path without the server context path
     * @param pathParameters The values of the placeholders of the consumer path
     * @param body           The request body: a byte array, an input stream or {@code null}
     * @param executor       The executor that builds the response when the route completes asynchronously
     * @param start          The {@link System#nanoTime()} the request was received, from which the request timeout counts
     * @return The response, completed when Camel has processed the exchange
     */
    CompletableFuture<MutableHttpResponse<?>> handle(HttpRequest<?> request, String path,
                                                     Map<String, String> pathParameters, @Nullable Object body,
                                                     Executor executor, long start) {
        if (isSuspended() || !isRunAllowed() || isTimedOut(start)) {
            LOG.debug("Consumer suspended or request timed out, cannot service request: {} {}", request.getMethodName(), path);
            closeBody(body);
            return CompletableFuture.completedFuture(HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE));
        }
        Exchange exchange;
        try {
            exchange = createExchange(false);
        } catch (RuntimeException e) {
            closeBody(body);
            return CompletableFuture.failedFuture(e);
        }
        exchange.setPattern(ExchangePattern.InOut);
        MicronautPlatformHttpBinding.RequestData requestData;
        try {
            requestData = binding.readRequest(exchange, request, path, pathParameters, body);
            createUoW(exchange);
            if (body instanceof InputStream stream) {
                // a streamed request body the route did not read must still be released
                exchange.getExchangeExtension().addOnCompletion(new SynchronizationAdapter() {
                    @Override
                    public void onDone(Exchange done) {
                        IOHelper.close(stream);
                    }
                });
            }
        } catch (Exception e) {
            // the exchange did not reach the processor, so it must be released here
            closeBody(body);
            releaseExchange(exchange, false);
            return CompletableFuture.failedFuture(e);
        }
        InFlight inFlight = new InFlight(exchange, requestData, body, executor, PropagatedContext.getOrEmpty());
        long timeout = getRequestTimeout();
        if (timeout > 0) {
            inFlight.scheduleTimeout(Math.max(1, timeout - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
        }
        inFlight.process();
        return inFlight.response;
    }

    private boolean isTimedOut(long start) {
        long timeout = getRequestTimeout();
        return timeout > 0 && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= timeout;
    }

    PlatformHttpPath getHttpPath() {
        return httpPath;
    }

    boolean allowsMethod(String method) {
        return methodNames.contains(method);
    }

    Set<String> getAllowedMethods() {
        return methodNames;
    }

    List<MediaType> getConsumes() {
        return consumes;
    }

    List<MediaType> getProduces() {
        return produces;
    }

    boolean isServerRequestValidation() {
        return getEndpoint().getComponent().isServerRequestValidation();
    }

    long getRequestTimeout() {
        return getEndpoint().getRequestTimeout();
    }

    boolean isUseStreaming() {
        return getEndpoint().isUseStreaming();
    }

    @Override
    public String toString() {
        return "MicronautPlatformHttpConsumer[" + httpPath + "]";
    }

    private static void closeBody(@Nullable Object body) {
        if (body instanceof InputStream stream) {
            IOHelper.close(stream);
        }
    }

    /**
     * @return The media types of an option, or an empty list if it has none
     */
    private static List<MediaType> mediaTypes(@Nullable String types) {
        if (types == null || types.isBlank()) {
            return List.of();
        }
        return Arrays.stream(types.split(","))
            .map(String::trim)
            .filter(t -> !t.isEmpty())
            .map(MediaType::of)
            .toList();
    }

    /**
     * @return Whether a media type is {@code *}{@code /*} without parameters: {@code *}{@code /*;charset=UTF-8} still
     * restricts the charset
     */
    private static boolean isAnyType(MediaType type) {
        return MediaType.ALL_TYPE.getName().equals(type.getName()) && type.getParametersMap().isEmpty();
    }

    /**
     * An exchange being routed for a request.
     */
    private final class InFlight {

        private final CompletableFuture<MutableHttpResponse<?>> response = new CompletableFuture<>();
        private final AtomicBoolean done = new AtomicBoolean();
        private final Exchange exchange;
        private final MicronautPlatformHttpBinding.RequestData requestData;
        private final @Nullable Object body;
        private final Executor executor;
        private final PropagatedContext propagatedContext;
        // guarded by this: whether Camel has processed the exchange, and whether the request timed out before
        private boolean processed;
        private boolean timedOut;
        private @Nullable CompletableFuture<@Nullable Void> timeoutTimer;

        InFlight(Exchange exchange, MicronautPlatformHttpBinding.RequestData requestData, @Nullable Object body,
                 Executor executor, PropagatedContext propagatedContext) {
            this.exchange = exchange;
            this.requestData = requestData;
            this.body = body;
            this.executor = executor;
            this.propagatedContext = propagatedContext;
        }

        void process() {
            try {
                getAsyncProcessor().process(exchange, doneSync -> {
                    if (doneSync) {
                        afterProcess();
                    } else {
                        // the route completed on a thread of its own, maybe an event loop: write the response
                        // on the executor, as the route itself started
                        try {
                            executor.execute(() -> {
                                try (var _ = propagatedContext.propagate()) {
                                    afterProcess();
                                }
                            });
                        } catch (RejectedExecutionException _) {
                            afterProcess();
                        }
                    }
                });
            } catch (Exception e) {
                exchange.setException(e);
                afterProcess();
            }
        }

        /**
         * Times the request out after a delay, unless Camel has processed the exchange by then. The
         * timer is cancelled when the exchange is processed, so that it does not keep the exchange, the
         * request body and the response until the deadline.
         *
         * @param delay The delay in milliseconds
         */
        void scheduleTimeout(long delay) {
            CompletableFuture<@Nullable Void> timer = new CompletableFuture<>();
            timer.completeOnTimeout(null, delay, TimeUnit.MILLISECONDS).thenRunAsync(this::timeout);
            synchronized (this) {
                if (processed) {
                    timer.cancel(false);
                } else {
                    timeoutTimer = timer;
                }
            }
        }

        /**
         * Answers with {@code 503 Service Unavailable}, stops routing the exchange at the next step and
         * releases the request body.
         */
        private void timeout() {
            // the exchange is released once processed, so it is only changed while it is not processed
            synchronized (this) {
                if (processed) {
                    return;
                }
                timedOut = true;
                exchange.setRouteStop(true);
                closeBody(body);
            }
            LOG.debug("Request timed out after {} ms: {}", getRequestTimeout(), httpPath);
            response.complete(HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE));
        }

        private void afterProcess() {
            boolean wasTimedOut;
            synchronized (this) {
                processed = true;
                wasTimedOut = timedOut;
                if (timeoutTimer != null) {
                    timeoutTimer.cancel(false);
                    timeoutTimer = null;
                }
            }
            if (wasTimedOut) {
                // nobody reads the response: release a stream the route opened for it
                closeBody(exchange.getMessage().getBody());
                complete();
                return;
            }
            MutableHttpResponse<?> httpResponse;
            try {
                httpResponse = binding.writeResponse(exchange, requestData);
            } catch (Exception e) {
                getExceptionHandler().handleException(
                    "Failed writing HTTP response url: " + getEndpoint().getPath() + " due to: " + e.getMessage(), e);
                if (getEndpoint().isHandleWriteResponseError()) {
                    Exception existing = exchange.getException();
                    if (existing != null) {
                        e.addSuppressed(existing);
                    }
                    exchange.setProperty(Exchange.EXCEPTION_CAUGHT, e);
                    exchange.setException(e);
                }
                httpResponse = HttpResponse.serverError();
            }
            if (httpResponse.getBody().orElse(null) instanceof InputStream stream) {
                // a streamed response: the exchange is done once the server has written the stream
                httpResponse.body(new CompletingInputStream(stream, this::complete));
                if (!response.complete(httpResponse)) {
                    IOHelper.close(stream);
                    complete();
                }
                return;
            }
            complete();
            response.complete(httpResponse);
        }

        private void complete() {
            if (done.compareAndSet(false, true)) {
                try {
                    doneUoW(exchange);
                } finally {
                    releaseExchange(exchange, false);
                }
            }
        }
    }

    /**
     * The body of a streamed response, which completes the exchange when the server closes it.
     */
    private static final class CompletingInputStream extends FilterInputStream {

        private final Runnable onClose;
        private final AtomicBoolean closed = new AtomicBoolean();

        CompletingInputStream(InputStream in, Runnable onClose) {
            super(in);
            this.onClose = onClose;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            return in.read(buffer, offset, length);
        }

        @Override
        public void close() throws IOException {
            if (closed.compareAndSet(false, true)) {
                try {
                    super.close();
                } finally {
                    onClose.run();
                }
            }
        }
    }
}
