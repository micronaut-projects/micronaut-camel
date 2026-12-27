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
package io.micronaut.camel.examples;

import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

/**
 * Temporary directories that a test creates for the properties of its application context, which JUnit's
 * {@code @TempDir} does not inject yet, and that are deleted once the Micronaut extension has closed the context:
 * when JUnit closes the extension context of the test class, after every after-all callback.
 *
 * <pre>{@code
 * @RegisterExtension
 * static final TemporaryDirectories TEMPORARY = new TemporaryDirectories();
 * }</pre>
 */
public final class TemporaryDirectories implements BeforeAllCallback {

    private final List<Path> directories = new CopyOnWriteArrayList<>();

    /**
     * @param prefix The prefix of the name of the directory
     * @return A new temporary directory, deleted with its content once the application context is closed
     */
    public Path create(String prefix) {
        try {
            Path directory = Files.createTempDirectory(prefix);
            directories.add(directory);
            return directory;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void beforeAll(ExtensionContext context) {
        // closed with the extension context of the class, once the application context is closed
        AutoCloseable deletion = this::deleteAll;
        context.getStore(ExtensionContext.Namespace.create(TemporaryDirectories.class)).put(TemporaryDirectories.class, deletion);
    }

    private void deleteAll() throws IOException {
        for (Path directory : directories) {
            if (Files.exists(directory)) {
                try (Stream<Path> paths = Files.walk(directory)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        }
        directories.clear();
    }
}
