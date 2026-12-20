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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * An HTTP server that records the requests it receives and answers them with a fixed response.
 */
final class RecordingServer implements AutoCloseable {

    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile Response response = new Response(200, Map.of("Content-Type", "text/plain"), "ok".getBytes(StandardCharsets.UTF_8));

    private RecordingServer(HttpServer server) {
        this.server = server;
    }

    static RecordingServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            RecordingServer recording = new RecordingServer(server);
            server.createContext("/", recording::handle);
            server.start();
            return recording;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    int port() {
        return server.getAddress().getPort();
    }

    String url() {
        return "http://localhost:" + port();
    }

    List<Request> requests() {
        return requests;
    }

    Request last() {
        if (requests.isEmpty()) {
            throw new AssertionError("No request received");
        }
        return requests.get(requests.size() - 1);
    }

    void respond(int status, Map<String, String> headers, String body) {
        respond(status, headers, body.getBytes(StandardCharsets.UTF_8));
    }

    void respond(int status, Map<String, String> headers, byte[] body) {
        response = new Response(status, headers, body);
    }

    void reset() {
        requests.clear();
        respond(200, Map.of("Content-Type", "text/plain"), "ok");
    }

    private void handle(HttpExchange exchange) throws IOException {
        byte[] body;
        try (InputStream in = exchange.getRequestBody()) {
            body = in.readAllBytes();
        }
        requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
            Map.copyOf(exchange.getRequestHeaders()), new String(body, StandardCharsets.UTF_8)));
        Response r = response;
        r.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        byte[] bytes = r.body();
        boolean noBody = r.status() == 204 || r.status() == 304 || "HEAD".equals(exchange.getRequestMethod());
        exchange.sendResponseHeaders(r.status(), noBody ? -1 : bytes.length);
        if (!noBody) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    /**
     * A recorded request.
     *
     * @param method  The method
     * @param uri     The URI: path and query
     * @param headers The headers, by name as normalized by the JDK server
     * @param body    The body
     */
    record Request(String method, String uri, Map<String, List<String>> headers, String body) {

        boolean hasHeader(String name) {
            return headers.keySet().stream().anyMatch(name::equalsIgnoreCase);
        }
    }

    private record Response(int status, Map<String, String> headers, byte[] body) {
    }
}
