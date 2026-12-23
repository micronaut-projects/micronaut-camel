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
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.platform.http.cookie.CookieHandler;
import org.apache.camel.support.DefaultHeaderFilterStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How the engine follows HTTP: bodiless responses, content negotiation, CORS preflight requests,
 * malformed requests, the precedence of the routes and of the path parameters.
 */
@MicronautTest
@Property(name = "spec.name", value = "PlatformHttpProtocolTest")
class PlatformHttpProtocolTest {

    static final AtomicBoolean DOWNLOAD_CLOSED = new AtomicBoolean();

    @Inject
    @Client("/")
    HttpClient httpClient;

    @Inject
    EmbeddedServer server;

    @Inject
    CamelContext camelContext;

    @Test
    void headResponseHasNoBody() throws IOException {
        RawHttp.Response response = send("HEAD /hello HTTP/1.1\r\nHost: localhost\r\n\r\n");

        assertEquals(200, response.status());
        assertEquals("", response.body());
    }

    @Test
    void notModifiedAndResetContentHaveNoBody() throws IOException {
        RawHttp.Response notModified = send("GET /status?code=304 HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assertEquals(304, notModified.status());
        assertEquals("", notModified.body());

        RawHttp.Response reset = send("GET /status?code=205 HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assertEquals(205, reset.status());
        assertEquals("", reset.body());
    }

    @Test
    void mostSpecificPrefixPathWins() {
        assertEquals("user 7 /s/api/v1/users/7/orders", client().retrieve("/s/api/v1/users/7/orders"));
        assertEquals("any /s/other", client().retrieve("/s/other"));
    }

    @Test
    void pathParameterWinsOverQueryParameter() {
        assertEquals("123", client().retrieve("/books/123?isbn=999"));
    }

    @Test
    void pathParametersAreNotResponseHeadersWhateverTheirCase() {
        HttpResponse<String> response = client().exchange(HttpRequest.GET("/items/42").header("ID", "x"), String.class);

        assertEquals("item 42", response.body());
        assertNull(response.header("id"));
    }

    @Test
    void corsPreflightIsAnsweredWithTheMethodsOfThePath() {
        HttpResponse<String> response = client().exchange(HttpRequest.OPTIONS("/hello")
            .header(HttpHeaders.ORIGIN, "http://localhost:8080")
            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"), String.class);

        assertEquals(HttpStatus.OK, response.status());
        assertEquals("GET,HEAD,OPTIONS", response.header(HttpHeaders.ALLOW));

        // an OPTIONS request that is no preflight is not allowed
        assertStatus(HttpStatus.METHOD_NOT_ALLOWED, () -> client().exchange(HttpRequest.OPTIONS("/hello")));
    }

    @Test
    void bodyWithoutContentTypeIsNotConsumed() throws IOException {
        RawHttp.Response untyped = send("POST /json-in HTTP/1.1\r\nHost: localhost\r\nContent-Length: 2\r\n\r\n{}");
        assertEquals(415, untyped.status());

        RawHttp.Response typed = send(
            "POST /json-in HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}");
        assertEquals(200, typed.status());
    }

    @Test
    void aTextBodyIsEncodedInTheCharsetOfTheResponse() {
        // the request is in ISO-8859-1, the response the route sets in UTF-8
        HttpResponse<byte[]> response = client().exchange(HttpRequest.POST("/charset-out", "x")
            .header(HttpHeaders.CONTENT_TYPE, "text/plain;charset=ISO-8859-1"), byte[].class);
        assertEquals("text/plain;charset=UTF-8", response.header(HttpHeaders.CONTENT_TYPE));
        assertArrayEquals("caf\u00e9".getBytes(StandardCharsets.UTF_8), response.body());
    }

    @Test
    void anyTypeInProducesAcceptsEveryType() {
        assertEquals("any", client().retrieve(HttpRequest.GET("/json-or-any").accept(MediaType.TEXT_XML_TYPE)));
        // but a request may refuse every type
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/json-or-any").header(HttpHeaders.ACCEPT, "*/*;q=0")));
    }

    @Test
    void onlyTheFirstRangesOfALongAcceptHeaderAreCheckedAgainstAProducedRange() {
        // the route produces */*;charset=UTF-8: each type is wanted, but not in UTF-8
        String refused = IntStream.range(0, 16)
            .mapToObj(i -> "x/t" + i + ", x/t" + i + ";charset=utf-8;q=0")
            .collect(Collectors.joining(", "));
        assertEquals("utf8", client().retrieve(
            HttpRequest.GET("/utf8-any").header(HttpHeaders.ACCEPT, refused.substring(refused.indexOf("x/t1,")) + ", text/plain")));
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/utf8-any").header(HttpHeaders.ACCEPT, refused + ", text/plain")));
    }

    @Test
    void zeroQualityRefusesAType() {
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/json-out").header(HttpHeaders.ACCEPT, "application/json;q=0, */*")));
        assertEquals("{}", client().retrieve(
            HttpRequest.GET("/json-out").header(HttpHeaders.ACCEPT, "application/json;q=0.5")));
    }

    @Test
    void theMostSpecificMatchingRangeDecides() {
        // a range of subtypes refuses JSON, although every type is accepted
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/json-out").header(HttpHeaders.ACCEPT, "application/*;q=0, */*;q=1")));
        // the type itself wins over a range that refuses it
        assertEquals("{}", client().retrieve(
            HttpRequest.GET("/json-out").header(HttpHeaders.ACCEPT, "application/*;q=0, application/json")));
        assertEquals("{}", client().retrieve(
            HttpRequest.GET("/json-out").header(HttpHeaders.ACCEPT, "*/*;q=0, application/*")));
    }

    @Test
    void theParametersOfARangeMustMatchTheProducedType() {
        // the route produces text/plain;format=fixed
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/fixed").header(HttpHeaders.ACCEPT, "text/plain;format=flowed")));
        // the format of text/plain is case-insensitive (RFC 3676, section 4)
        assertEquals("fixed", client().retrieve(
            HttpRequest.GET("/fixed").header(HttpHeaders.ACCEPT, "text/plain;format=FIXED")));
        assertEquals("fixed", client().retrieve(
            HttpRequest.GET("/fixed").header(HttpHeaders.ACCEPT, "text/plain")));
        // a range with the parameters is more specific than the type without them
        assertEquals("fixed", client().retrieve(
            HttpRequest.GET("/fixed").header(HttpHeaders.ACCEPT, "text/plain;q=0, text/plain;format=fixed")));
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/fixed").header(HttpHeaders.ACCEPT, "text/plain, text/plain;format=fixed;q=0")));
        // at each level of a range, whatever the order of the header
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/fixed").header(HttpHeaders.ACCEPT, "text/*, text/*;format=fixed;q=0")));
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/fixed").header(HttpHeaders.ACCEPT, "text/*;format=fixed;q=0, text/*")));
        assertEquals("fixed", client().retrieve(
            HttpRequest.GET("/fixed").header(HttpHeaders.ACCEPT, "text/*;q=0, text/*;format=fixed")));
    }

    @Test
    void aRouteThatProducesARangeKeepsTheParametersItDeclares() {
        // the route produces text/*;charset=UTF-8
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/utf8-text").header(HttpHeaders.ACCEPT, "text/plain;charset=ISO-8859-1")));
        assertEquals("utf8", client().retrieve(
            HttpRequest.GET("/utf8-text").header(HttpHeaders.ACCEPT, "text/plain;charset=utf-8")));
        assertEquals("utf8", client().retrieve(
            HttpRequest.GET("/utf8-text").header(HttpHeaders.ACCEPT, "text/html;level=1")));
        // every type the route produces is text
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/utf8-text").header(HttpHeaders.ACCEPT, "*/*, text/*;q=0")));
    }

    @Test
    void anyTypeWithParametersStillRestrictsThem() {
        // the route produces */*;charset=UTF-8
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/utf8-any").header(HttpHeaders.ACCEPT, "text/plain;charset=ISO-8859-1")));
        assertEquals("utf8", client().retrieve(
            HttpRequest.GET("/utf8-any").header(HttpHeaders.ACCEPT, "text/plain")));
        // refusing one type leaves the others the route can produce
        assertEquals("utf8", client().retrieve(
            HttpRequest.GET("/utf8-any").header(HttpHeaders.ACCEPT, "text/*, application/json;q=0")));
    }

    @Test
    void theParametersARouteConsumesMustBeThoseOfTheContent() {
        // the route consumes text/plain;format=fixed
        assertStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE, () -> client().retrieve(HttpRequest.POST("/fixed-in", "x")
            .header(HttpHeaders.CONTENT_TYPE, "text/plain;format=flowed")));
        assertStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE, () -> client().retrieve(HttpRequest.POST("/fixed-in", "x")
            .header(HttpHeaders.CONTENT_TYPE, "text/plain")));
        assertEquals("in", client().retrieve(HttpRequest.POST("/fixed-in", "x")
            .header(HttpHeaders.CONTENT_TYPE, "text/plain;format=Fixed;charset=UTF-8")));
    }

    @Test
    void parameterValuesAreComparedAsTheirParameterDefines() {
        // the route produces multipart/mixed;boundary=PartA: a boundary is case-sensitive, quoted or not
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(
            HttpRequest.GET("/parts").header(HttpHeaders.ACCEPT, "multipart/mixed;boundary=parta")));
        assertEquals("parts", client().retrieve(
            HttpRequest.GET("/parts").header(HttpHeaders.ACCEPT, "multipart/mixed;boundary=PartA")));
        assertEquals("parts", client().retrieve(
            HttpRequest.GET("/parts").header(HttpHeaders.ACCEPT, "multipart/mixed;boundary=\"PartA\"")));
    }

    @Test
    void aRouteThatConsumesTheRequestButProducesNoAcceptableTypeAnswers406() {
        // one route consumes JSON and produces JSON, the other consumes XML
        assertStatus(HttpStatus.NOT_ACCEPTABLE, () -> client().retrieve(HttpRequest.POST("/negotiated", "{}")
            .contentType(MediaType.APPLICATION_JSON_TYPE).accept(MediaType.TEXT_PLAIN_TYPE)));
        assertStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE, () -> client().retrieve(HttpRequest.POST("/negotiated", "x")
            .contentType(MediaType.TEXT_PLAIN_TYPE).accept(MediaType.TEXT_PLAIN_TYPE)));
    }

    @Test
    void theHeaderFilterStrategyAppliesToPathParameters() {
        assertEquals("[] 7", client().retrieve("/vault/s3cret/7"));
    }

    @Test
    void malformedPercentEncodingIsABadRequest() throws IOException {
        assertEquals(400, send("GET /books/%ZZ HTTP/1.1\r\nHost: localhost\r\n\r\n").status());
        assertEquals(400, send("GET /hello?name=%ZZ HTTP/1.1\r\nHost: localhost\r\n\r\n").status());
        assertEquals(400, send("POST /form HTTP/1.1\r\nHost: localhost\r\n"
            + "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: 6\r\n\r\na=%ZZ1").status());
    }

    @Test
    void removedCookieKeepsTheConfiguredAttributes() {
        HttpResponse<String> response = client().exchange(HttpRequest.GET("/logout"), String.class);

        String cookie = response.getHeaders().get(HttpHeaders.SET_COOKIE).toLowerCase(Locale.ENGLISH);
        assertTrue(cookie.startsWith("session="), cookie);
        assertTrue(cookie.contains("max-age=0"), cookie);
        assertTrue(cookie.contains("domain=example.com"), cookie);
        assertTrue(cookie.contains("path=/app"), cookie);
        assertTrue(cookie.contains("secure"), cookie);
        assertTrue(cookie.contains("httponly"), cookie);
        assertTrue(cookie.contains("samesite=strict"), cookie);
    }

    @Test
    void streamedResponseIsWrittenAndClosed() throws Exception {
        DOWNLOAD_CLOSED.set(false);

        assertEquals("streamed content", client().retrieve("/download"));

        long deadline = System.currentTimeMillis() + 5000;
        while ((!DOWNLOAD_CLOSED.get() || camelContext.getInflightRepository().size() > 0)
            && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(DOWNLOAD_CLOSED.get());
        assertEquals(0, camelContext.getInflightRepository().size());
    }

    private RawHttp.Response send(String request) throws IOException {
        return RawHttp.send(server.getPort(), request);
    }

    private BlockingHttpClient client() {
        return httpClient.toBlocking();
    }

    private static void assertStatus(HttpStatus status, Executable executable) {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, executable);
        assertEquals(status, e.getStatus());
    }

    /**
     * Keeps the {@code secret} path parameter out of the message.
     */
    @Singleton
    @Named("pathFilter")
    @Requires(property = "spec.name", value = "PlatformHttpProtocolTest")
    static class PathFilter extends DefaultHeaderFilterStrategy {
        PathFilter() {
            setInFilter(Set.of("secret"));
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "PlatformHttpProtocolTest")
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            from("platform-http:/hello?httpMethodRestrict=GET,HEAD")
                .setBody(constant("Hello World"));

            from("platform-http:/status")
                .setHeader(Exchange.HTTP_RESPONSE_CODE, header("code"))
                .setBody(constant("not empty"));

            from("platform-http:/s/*")
                .setBody(simple("any ${header.CamelHttpPath}"));

            from("platform-http:/s/api/v1/users/{id}/*")
                .setBody(simple("user ${header.id} ${header.CamelHttpPath}"));

            from("platform-http:/books/{isbn}")
                .setBody(header("isbn"));

            from("platform-http:/items/{id}?returnHttpRequestHeaders=true")
                .setBody(simple("item ${header.id}"));

            from("platform-http:/json-in?httpMethodRestrict=POST&consumes=application/json")
                .setBody(constant("ok"));

            from("platform-http:/charset-out?httpMethodRestrict=POST")
                .setHeader(Exchange.CONTENT_TYPE, constant("text/plain;charset=UTF-8"))
                .setBody(constant("caf\u00e9"));

            from("platform-http:/json-or-any?produces=application/json,*/*")
                .setBody(constant("any"));

            from("platform-http:/fixed?produces=text/plain;format=fixed")
                .setBody(constant("fixed"));

            from("platform-http:/utf8-text?produces=text/*;charset=UTF-8")
                .setBody(constant("utf8"));

            from("platform-http:/utf8-any?produces=*/*;charset=UTF-8")
                .setBody(constant("utf8"));

            from("platform-http:/fixed-in?httpMethodRestrict=POST&consumes=text/plain;format=fixed")
                .setBody(constant("in"));

            from("platform-http:/parts?produces=multipart/mixed;boundary=PartA")
                .setBody(constant("parts"));

            from("platform-http:/json-out?produces=application/json")
                .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
                .setBody(constant("{}"));

            from("platform-http:/negotiated?httpMethodRestrict=POST&consumes=application/json&produces=application/json")
                .setBody(constant("{}"));
            from("platform-http:/negotiated?httpMethodRestrict=POST&consumes=application/xml")
                .setBody(constant("<x/>"));

            from("platform-http:/vault/{secret}/{id}?headerFilterStrategy=#pathFilter")
                .setBody(simple("[${header.secret}] ${header.id}"));

            from("platform-http:/form?httpMethodRestrict=POST")
                .setBody(simple("${header.a}"));

            from("platform-http:/logout?useCookieHandler=true&cookieDomain=example.com&cookiePath=/app"
                + "&cookieSecure=true&cookieHttpOnly=true&cookieSameSite=Strict")
                .process(e -> e.getProperty(Exchange.COOKIE_HANDLER, CookieHandler.class).removeCookie("session"))
                .setBody(constant("bye"));

            from("platform-http:/download?useStreaming=true")
                .process(e -> e.getMessage().setBody(
                    new ByteArrayInputStream("streamed content".getBytes(StandardCharsets.UTF_8)) {
                        @Override
                        public void close() throws IOException {
                            DOWNLOAD_CLOSED.set(true);
                            super.close();
                        }
                    }));
        }
    }
}
