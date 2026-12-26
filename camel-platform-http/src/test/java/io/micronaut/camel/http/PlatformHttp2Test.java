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

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * An HTTP/2 request body needs neither {@code Content-Length} nor {@code Transfer-Encoding}.
 */
@MicronautTest
@Property(name = "spec.name", value = "PlatformHttp2Test")
@Property(name = "micronaut.server.http-version", value = "2.0")
class PlatformHttp2Test {

    @Inject
    EmbeddedServer server;

    @Test
    void anUntypedBodyWithoutLengthIsNotConsumed() throws Exception {
        try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build()) {
            URI uri = URI.create("http://localhost:" + server.getPort() + "/h2/json-in");
            // upgrades the connection to HTTP/2, then a request without a body is served
            client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
            HttpResponse<String> bodiless = client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(HttpClient.Version.HTTP_2, bodiless.version());
            assertEquals(200, bodiless.statusCode());

            // a body of unknown length is sent as DATA frames, without Content-Length
            HttpResponse<String> untyped = client.send(HttpRequest.newBuilder(uri)
                .POST(HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofString("{}")))
                .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(HttpClient.Version.HTTP_2, untyped.version());
            assertEquals(415, untyped.statusCode());

            HttpResponse<String> typed = client.send(HttpRequest.newBuilder(uri)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofString("{}")))
                .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, typed.statusCode());
            assertEquals("ok {}", typed.body());
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "PlatformHttp2Test")
    static class Routes extends RouteBuilder {
        @Override
        public void configure() {
            from("platform-http:/h2/json-in?httpMethodRestrict=GET,POST&consumes=application/json")
                .setBody(simple("ok ${body}"));
        }
    }
}
