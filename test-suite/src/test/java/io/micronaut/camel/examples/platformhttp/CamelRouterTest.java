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
package io.micronaut.camel.examples.platformhttp;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ports the {@code platform-http} example of camel-spring-boot-examples.
 * <p>
 * The REST DSL routes are served by the Micronaut HTTP server through {@code micronaut-camel-platform-http} instead of
 * Spring MVC through {@code camel-platform-http-starter}. The {@code todoService} Spring service is a named
 * Micronaut singleton. The example has no test: this one makes the requests of its README with the Micronaut
 * HTTP client.
 */
@MicronautTest(environments = "example-platform-http")
class CamelRouterTest {

    @Inject
    @Client("/")
    HttpClient httpClient;

    @Test
    void managesTodos() {
        BlockingHttpClient client = httpClient.toBlocking();

        HttpResponse<Todo> created = client.exchange(HttpRequest.POST("/todos",
                "{\"title\":\"Todo title\", \"completed\":\"false\", \"order\": 1, \"url\":\"\"}")
            .contentType(MediaType.APPLICATION_JSON_TYPE), Todo.class);
        // the status the route advertises for a creation, with the created todo
        assertEquals(HttpStatus.OK, created.status());
        assertEquals(1, created.body().getId());
        assertEquals("Todo title", created.body().getTitle());
        // a second todo, which stays incomplete
        Todo other = client.retrieve(HttpRequest.POST("/todos", "{\"title\":\"Other\", \"completed\":false, \"order\": 2, \"url\":\"\"}")
            .contentType(MediaType.APPLICATION_JSON_TYPE), Todo.class);

        Todo[] all = client.retrieve(HttpRequest.GET("/todos"), Todo[].class);
        assertEquals(2, all.length);

        HttpResponse<Todo> updated = client.exchange(HttpRequest.PATCH("/todos/1", "{\"title\":\"Done\", \"completed\":true}")
            .contentType(MediaType.APPLICATION_JSON_TYPE), Todo.class);
        // the status the route advertises for an update, with the updated todo
        assertEquals(HttpStatus.OK, updated.status());
        assertTrue(updated.body().getCompleted());

        Todo found = client.retrieve(HttpRequest.GET("/todos/1"), Todo.class);
        assertEquals("Done", found.getTitle());
        // the fields the PATCH does not have are kept
        assertEquals(1, found.getOrder());
        assertEquals("", found.getUrl());

        assertEquals("1", client.retrieve(HttpRequest.DELETE("/todos")));
        // the bulk delete only removes the completed todo
        assertEquals(1, client.retrieve(HttpRequest.GET("/todos"), Todo[].class).length);

        HttpResponse<String> deleted = client.exchange(HttpRequest.DELETE("/todos/" + other.getId()), String.class);
        // deleteOne returns nothing
        assertEquals(HttpStatus.NO_CONTENT, deleted.status());
        assertEquals(0, client.retrieve(HttpRequest.GET("/todos"), Todo[].class).length);
    }
}
