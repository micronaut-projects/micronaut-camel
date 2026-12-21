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

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformHttpPathTest {

    @Test
    void oneTrailingSlashIsRemovedAsByMicronautSecurity() {
        assertEquals("/admin/stats", PlatformHttpPath.normalize("/admin/stats/"));
        assertEquals("/admin/stats/", PlatformHttpPath.normalize("/admin/stats//"));
        assertEquals("/", PlatformHttpPath.normalize("/"));
        assertEquals("/", PlatformHttpPath.normalize(""));
    }

    @Test
    void staticPathsMatchExactly() {
        PlatformHttpPath path = PlatformHttpPath.of("/admin/stats/", false);

        assertTrue(path.isStatic());
        assertEquals(Map.of(), path.match("/admin/stats"));
        assertNull(path.match("/admin/statsx"));
        assertNull(path.match("/admin/stats/x"));
    }

    @Test
    void placeholdersAreDecoded() {
        PlatformHttpPath path = PlatformHttpPath.of("/files/{name}.txt", false);

        assertEquals(Map.of("name", "a b+c"), path.match("/files/a%20b+c.txt"));
        assertNull(path.match("/files/a/b.txt"));
    }

    @Test
    void malformedPlaceholderIsABadRequest() {
        PlatformHttpPath path = PlatformHttpPath.of("/users/{id}", false);

        HttpStatusException e = assertThrows(HttpStatusException.class, () -> path.match("/users/%ZZ"));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
    }

    @Test
    void prefixPathsMatchTheirSubPaths() {
        PlatformHttpPath root = PlatformHttpPath.of("/*", false);
        assertEquals(Map.of(), root.match("/"));
        assertEquals(Map.of(), root.match("/a/b"));

        PlatformHttpPath files = PlatformHttpPath.of("/files", true);
        assertEquals(Map.of(), files.match("/files"));
        assertEquals(Map.of(), files.match("/files/a/b"));
        assertNull(files.match("/filesx"));
    }

    @Test
    void pathsAreComparedSegmentBySegment() {
        List<String> expected = List.of(
            "/api/v1/users/me",
            "/api/v1/users/{id}.json",
            "/api/v1/users/{id}/orders",
            "/api/v1/users/{id}",
            "/api/v1/users/{id}*",
            "/files",
            "/api*",
            "/files*",
            "/{a}/b",
            "/{a}/{b}",
            "/*");
        List<PlatformHttpPath> paths = new ArrayList<>();
        for (int i = expected.size() - 1; i >= 0; i--) {
            paths.add(PlatformHttpPath.of(expected.get(i), false));
        }

        paths.sort(PlatformHttpPath.SPECIFICITY);

        assertEquals(expected, paths.stream().map(PlatformHttpPath::toString).toList());
    }
}
