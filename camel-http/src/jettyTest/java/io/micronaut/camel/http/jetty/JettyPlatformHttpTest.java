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
package io.micronaut.camel.http.jetty;

import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.ResponseFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.rest.RestBindingMode;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The engine on a servlet container, Jetty, instead of Netty.
 */
@MicronautTest
class JettyPlatformHttpTest {

    @Inject
    @Client("/")
    HttpClient httpClient;

    @Inject
    EmbeddedServer server;

    @Test
    void runsOnJetty() {
        assertTrue(server.getClass().getName().contains("Jetty"), server.getClass().getName());
    }

    @Test
    void servesRoutesWithPathParameters() {
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.GET("/users/42"), String.class);

        assertEquals("user 42", response.body());
        assertEquals("true", response.header("X-Filtered"));
    }

    @Test
    void echoesThePostedBody() {
        assertEquals("ping", httpClient.toBlocking().retrieve(HttpRequest.POST("/echo", "ping")
            .contentType(MediaType.TEXT_PLAIN_TYPE)));
    }

    @Test
    void roundTripsJsonWithTheRestDsl() {
        String json = httpClient.toBlocking().retrieve(HttpRequest.POST("/greetings", "{\"name\":\"Fred\"}")
            .contentType(MediaType.APPLICATION_JSON_TYPE));

        assertEquals("{\"name\":\"Hello Fred\"}", json);
    }

    @Test
    void controllersStillWork() {
        assertEquals("controller", httpClient.toBlocking().retrieve("/controller"));
    }

    @Test
    void unknownPathsAndMethodsAreRejected() {
        HttpClientResponseException notFound = assertThrows(HttpClientResponseException.class,
            () -> httpClient.toBlocking().retrieve("/missing"));
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatus());

        HttpClientResponseException notAllowed = assertThrows(HttpClientResponseException.class,
            () -> httpClient.toBlocking().retrieve(HttpRequest.GET("/echo")));
        assertEquals(HttpStatus.METHOD_NOT_ALLOWED, notAllowed.getStatus());
        assertEquals("POST", notAllowed.getResponse().header(HttpHeaders.ALLOW));
    }

    @Test
    void exceptionsAreInternalServerErrors() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> httpClient.toBlocking().retrieve("/boom"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, e.getStatus());
    }

    @Test
    void streamsAResponseBody() {
        assertEquals("streamed content", httpClient.toBlocking().retrieve("/download"));
    }

    @Test
    void doesNotReflectQueryParameters() {
        HttpResponse<String> response = httpClient.toBlocking().exchange(
            HttpRequest.GET("/users/42?Set-Cookie=SESSION%3Dattacker"), String.class);

        assertEquals("user 42", response.body());
        assertNull(response.header(HttpHeaders.SET_COOKIE));
    }

    @Test
    void dropsResponseHeadersThatWouldSplitTheResponse() throws IOException {
        try (Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(10_000);
            OutputStream out = socket.getOutputStream();
            out.write(("GET /set-header?value=v%0D%0AInjected:%20yes HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = socket.getInputStream();
            String response = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);

            assertTrue(response.startsWith("HTTP/1.1 200"), response);
            assertFalse(response.toLowerCase().contains("\r\ninjected:"), response);
        }
    }

    /**
     * A greeting.
     *
     * @param name The name
     */
    public record Greeting(String name) {
    }

    @Singleton
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            restConfiguration().bindingMode(RestBindingMode.json);

            rest("/greetings").post().type(Greeting.class).outType(Greeting.class).to("direct:greet");

            from("direct:greet")
                .process(e -> e.getMessage().setBody(new Greeting("Hello " + e.getMessage().getBody(Greeting.class).name())));

            from("platform-http:/users/{id}?httpMethodRestrict=GET")
                .setBody(simple("user ${header.id}"));

            from("platform-http:/echo?httpMethodRestrict=POST")
                .convertBodyTo(String.class);

            from("platform-http:/boom")
                .throwException(new IllegalStateException("Kaboom"));

            from("platform-http:/download?useStreaming=true")
                .process(e -> e.getMessage().setBody(new ByteArrayInputStream("streamed content".getBytes(StandardCharsets.UTF_8))));

            from("platform-http:/set-header")
                .setHeader("X-Echo", header("value"))
                .setBody(constant("set"));
        }
    }

    @Controller
    static class TestController {

        @Get(uri = "/controller", produces = MediaType.TEXT_PLAIN)
        String controller() {
            return "controller";
        }
    }

    @ServerFilter("/users/**")
    static class MarkingFilter {

        @ResponseFilter
        void mark(MutableHttpResponse<?> response) {
            response.header("X-Filtered", "true");
        }
    }
}
