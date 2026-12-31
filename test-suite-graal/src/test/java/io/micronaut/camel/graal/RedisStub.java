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
package io.micronaut.camel.graal;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Answers the Redis commands of a test in its own process, as a native test runs without containers.
 */
final class RedisStub implements AutoCloseable {

    private final Map<String, String> values = new ConcurrentHashMap<>();
    private final Map<String, OutputStream> subscribers = new ConcurrentHashMap<>();
    private final ServerSocket server;

    RedisStub() {
        try {
            server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread.ofPlatform().daemon().start(this::accept);
    }

    String uri() {
        return "redis://127.0.0.1:" + server.getLocalPort();
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                Thread.ofPlatform().daemon().start(() -> serve(socket));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket socket) {
        try (socket) {
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            String header = line(in);
            while (header != null) {
                String[] command = new String[Integer.parseInt(header.substring(1))];
                for (int i = 0; i < command.length; i++) {
                    int length = Integer.parseInt(line(in).substring(1));
                    command[i] = new String(in.readNBytes(length), StandardCharsets.UTF_8);
                    line(in);
                }
                write(out, reply(command, out));
                header = line(in);
            }
        } catch (IOException e) {
            // the client is gone
        }
    }

    private String reply(String[] command, OutputStream out) throws IOException {
        switch (command[0]) {
            case "SET" -> {
                values.put(command[1], command[2]);
                return "+OK\r\n";
            }
            case "GET" -> {
                String value = values.get(command[1]);
                return value == null ? "$-1\r\n" : bulk(value);
            }
            case "SUBSCRIBE" -> {
                subscribers.put(command[1], out);
                return "*3\r\n" + bulk("subscribe") + bulk(command[1]) + ":1\r\n";
            }
            case "PUBLISH" -> {
                OutputStream subscriber = subscribers.get(command[1]);
                if (subscriber != null) {
                    write(subscriber, "*3\r\n" + bulk("message") + bulk(command[1]) + bulk(command[2]));
                }
                return subscriber == null ? ":0\r\n" : ":1\r\n";
            }
            case "PING" -> {
                return "+PONG\r\n";
            }
            case "CLIENT" -> {
                return "+OK\r\n";
            }
            default -> {
                // HELLO: the client then uses the older protocol
                return "-ERR unknown command '" + command[0] + "'\r\n";
            }
        }
    }

    private static String bulk(String value) {
        return "$" + value.getBytes(StandardCharsets.UTF_8).length + "\r\n" + value + "\r\n";
    }

    private static void write(OutputStream out, String reply) throws IOException {
        synchronized (out) {
            out.write(reply.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        int next = in.read();
        while (next != '\r') {
            if (next < 0) {
                return null;
            }
            line.append((char) next);
            next = in.read();
        }
        in.read();
        return line.toString();
    }
}
