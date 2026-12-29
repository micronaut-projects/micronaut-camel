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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Sends a request as written, on its own connection, and returns the response as received, so the tests
 * see what the server writes: a body after a HEAD request, a missing Content-Type.
 */
final class RawHttp {

    private RawHttp() {
    }

    /**
     * @param port    The server port
     * @param request The request head and body, with CRLF line ends; {@code Connection: close} is added
     * @return The response, head and body
     * @throws IOException if the exchange fails
     */
    static Response send(int port, String request) throws IOException {
        int headEnd = request.indexOf("\r\n\r\n");
        String head = request.substring(0, headEnd);
        String rest = request.substring(headEnd);
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(10_000);
            OutputStream out = socket.getOutputStream();
            out.write((head + "\r\nConnection: close" + rest).getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = socket.getInputStream();
            String response = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            int bodyStart = response.indexOf("\r\n\r\n");
            return new Response(response.substring(0, bodyStart), response.substring(bodyStart + 4));
        }
    }

    /**
     * A response.
     *
     * @param head The status line and headers
     * @param body The bytes after the head
     */
    record Response(String head, String body) {

        int status() {
            return Integer.parseInt(head.substring(9, 12));
        }

        boolean hasHeader(String name) {
            return head.toLowerCase().contains("\r\n" + name.toLowerCase() + ":");
        }
    }
}
