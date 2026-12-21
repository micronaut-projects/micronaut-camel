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
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.security.authentication.AuthenticationRequest;
import io.micronaut.security.authentication.AuthenticationResponse;
import io.micronaut.security.authentication.provider.HttpRequestAuthenticationProvider;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The request data a route receives as headers does not come back in the response, and the paths of
 * the routes are matched as Micronaut Security matches its {@code intercept-url-map} patterns.
 */
@MicronautTest
@Property(name = "spec.name", value = "PlatformHttpSecurityTest")
@Property(name = "micronaut.security.enabled", value = "true")
@Property(name = "micronaut.security.intercept-url-map[0].pattern", value = "/admin/stats")
@Property(name = "micronaut.security.intercept-url-map[0].access[0]", value = "isAuthenticated()")
@Property(name = "micronaut.security.intercept-url-map[1].pattern", value = "/**")
@Property(name = "micronaut.security.intercept-url-map[1].access[0]", value = "isAnonymous()")
class PlatformHttpSecurityTest {

    @Inject
    @Client("/")
    HttpClient httpClient;

    @Inject
    EmbeddedServer server;

    @Test
    void queryParametersAreNotReflectedAsResponseHeaders() {
        HttpResponse<String> response = client().exchange(HttpRequest.GET(
            "/greet?name=Fred&Set-Cookie=SESSION%3Dattacker%3BPath%3D%2F"
                + "&Access-Control-Allow-Origin=https%3A%2F%2Fevil.example&Access-Control-Allow-Credentials=true"
                + "&Location=https%3A%2F%2Fevil.example"), String.class);

        assertEquals("Hello Fred", response.body());
        assertNull(response.header(HttpHeaders.SET_COOKIE));
        assertNull(response.header(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        assertNull(response.header(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));
        assertNull(response.header(HttpHeaders.LOCATION));
        assertNull(response.header("name"));
    }

    @Test
    void formParametersAreNotReflectedAsResponseHeaders() {
        HttpResponse<String> response = client().exchange(HttpRequest.POST("/form",
                "a=1&Set-Cookie=SESSION%3Dattacker&Access-Control-Allow-Origin=https%3A%2F%2Fevil.example")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE), String.class);

        assertEquals("form 1", response.body());
        assertNull(response.header(HttpHeaders.SET_COOKIE));
        assertNull(response.header(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        assertNull(response.header("a"));
    }

    @Test
    void requestHeadersAreNotReflectedByDefault() {
        HttpResponse<String> response = client().exchange(HttpRequest.GET("/plain")
            .header("cookie", "secret=1")
            .header("authorization", "Basic dXNlcjpwYXNz")
            .header("X-Request-Id", "abc"), String.class);

        assertEquals("plain", response.body());
        assertNull(response.header(HttpHeaders.COOKIE));
        assertNull(response.header(HttpHeaders.AUTHORIZATION));
        assertNull(response.header("X-Request-Id"));
    }

    @Test
    void credentialsAreNeverReflected() {
        HttpResponse<String> response = client().exchange(HttpRequest.GET("/plain-returned?lang=en")
            .header("cookie", "secret=1")
            .header("authorization", "Basic dXNlcjpwYXNz")
            .header("Proxy-Authorization", "Basic dXNlcjpwYXNz")
            .header("Referer", "https://example.com/")
            .header("X-Request-Id", "abc"), String.class);

        // returnHttpRequestHeaders=true returns the request headers, but never the credentials or parameters
        assertEquals("abc", response.header("X-Request-Id"));
        assertNull(response.header(HttpHeaders.COOKIE));
        assertNull(response.header(HttpHeaders.AUTHORIZATION));
        assertNull(response.header(HttpHeaders.PROXY_AUTHORIZATION));
        assertNull(response.header(HttpHeaders.REFERER));
        assertNull(response.header(HttpHeaders.HOST));
        assertNull(response.header("lang"));
    }

    @Test
    void headersSetByTheRouteAreKept() {
        HttpResponse<String> response = client().exchange(HttpRequest.GET("/override?lang=evil")
            .header("X-Request-Id", "abc"), String.class);

        assertEquals("en", response.header("lang"));
        assertEquals("from route", response.header("X-Request-Id"));
    }

    @Test
    void invalidResponseHeadersAreDropped() throws IOException {
        // a CR LF in a header name or value cannot split the response, nor fail it
        RawHttp.Response crlfName = RawHttp.send(server.getPort(),
            "GET /set-header?name=X-A%0D%0AInjected:%20yes&value=v HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assertEquals(200, crlfName.status());
        assertFalse(crlfName.hasHeader("Injected"), crlfName.head());

        RawHttp.Response crlfValue = RawHttp.send(server.getPort(),
            "GET /set-header?name=X-A&value=v%0D%0AInjected:%20yes HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assertEquals(200, crlfValue.status());
        assertFalse(crlfValue.hasHeader("Injected"), crlfValue.head());
        assertFalse(crlfValue.hasHeader("X-A"), crlfValue.head());

        RawHttp.Response space = RawHttp.send(server.getPort(),
            "GET /set-header?name=bad%20name&value=v HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assertEquals(200, space.status());

        RawHttp.Response valid = RawHttp.send(server.getPort(),
            "GET /set-header?name=X-A&value=v HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assertEquals(200, valid.status());
        assertFalse(valid.hasHeader("name"), valid.head());
        assertEquals(true, valid.hasHeader("X-A"), valid.head());
    }

    @Test
    void trailingSlashesDoNotBypassInterceptUrlMapRules() {
        for (String path : new String[] {"/admin/stats", "/admin/stats/"}) {
            HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
                () -> client().retrieve(path), path);
            assertEquals(HttpStatus.UNAUTHORIZED, e.getStatus(), path);

            assertEquals("stats", client().retrieve(HttpRequest.GET(path).basicAuth("user", "pass")), path);
        }
        // the rules see /admin/stats/, as the route does, which does not serve it
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client().retrieve(HttpRequest.GET("/admin/stats//").basicAuth("user", "pass")));
        assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
    }

    private BlockingHttpClient client() {
        return httpClient.toBlocking();
    }

    @Singleton
    @Requires(property = "spec.name", value = "PlatformHttpSecurityTest")
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            from("platform-http:/greet")
                .setBody(simple("Hello ${header.name}"));

            from("platform-http:/form?httpMethodRestrict=POST")
                .setBody(simple("form ${header.a}"));

            from("platform-http:/plain")
                .setBody(constant("plain"));

            from("platform-http:/plain-returned?returnHttpRequestHeaders=true")
                .setBody(constant("plain"));

            from("platform-http:/override")
                .setHeader("lang", constant("en"))
                .setHeader("X-Request-Id", constant("from route"))
                .setBody(constant("override"));

            from("platform-http:/set-header")
                .process(e -> e.getMessage().setHeader(e.getMessage().getHeader("name", String.class),
                    e.getMessage().getHeader("value", String.class)))
                .setBody(constant("set"));

            from("platform-http:/admin/stats")
                .setBody(constant("stats"));
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "PlatformHttpSecurityTest")
    static class Users implements HttpRequestAuthenticationProvider<Object> {

        @Override
        public AuthenticationResponse authenticate(HttpRequest<Object> request,
                                                   AuthenticationRequest<String, String> authenticationRequest) {
            if ("user".equals(authenticationRequest.getIdentity()) && "pass".equals(authenticationRequest.getSecret())) {
                return AuthenticationResponse.success("user");
            }
            return AuthenticationResponse.failure();
        }
    }
}
