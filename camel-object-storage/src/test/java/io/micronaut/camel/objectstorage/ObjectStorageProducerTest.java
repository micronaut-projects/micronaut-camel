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
package io.micronaut.camel.objectstorage;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.objectstorage.ObjectStorageEntry;
import io.micronaut.objectstorage.ObjectStorageOperations;
import io.micronaut.objectstorage.request.UploadRequest;
import io.micronaut.objectstorage.response.UploadResponse;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.Exchange;
import org.apache.camel.FluentProducerTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "ObjectStorageProducerTest")
@Property(name = "micronaut.object-storage.local.files.path", value = "build/tmp/object-storage-producer-test/files")
class ObjectStorageProducerTest {

    @Inject
    FluentProducerTemplate producer;

    @Inject
    @Named("recording")
    RecordingOperations recording;

    @BeforeEach
    void reset() {
        recording.reset();
    }

    @ParameterizedTest
    @ValueSource(strings = {"../outside.txt", "a/../../outside.txt", "..\\outside.txt", "./a.txt", "/etc/passwd", "\\outside.txt",
        "a\u0000.txt", " ", "",
        // the paths that Windows resolves outside the storage
        "C:/Windows/win.ini", "c:outside.txt", "Z:\\outside.txt", ".. /outside.txt", "a/. ./../outside.txt", "a/...\\outside.txt"})
    void keysThatLeaveTheStorageAreRejected(String key) {
        for (String operation : new String[] {"upload", "retrieve", "delete", "exists"}) {
            Exchange exchange = producer.to("object-storage:files?operation=" + operation)
                .withHeader(ObjectStorageConstants.KEY, key)
                .withBody("data")
                .send();

            assertInstanceOf(IllegalArgumentException.class, exchange.getException(), operation + " " + key);
        }
        assertFalse(Files.exists(Path.of("build/tmp/object-storage-producer-test/outside.txt")));
    }

    @Test
    void theFileNameHeaderIsCheckedToo() {
        Exchange exchange = producer.to("object-storage:files")
            .withHeader(Exchange.FILE_NAME, "../../escaped.txt")
            .withBody("data")
            .send();

        assertInstanceOf(IllegalArgumentException.class, exchange.getException());
    }

    @Test
    void theDestinationKeyOfACopyIsChecked() {
        producer.to("object-storage:files?key=source.txt").withBody("data").send();

        Exchange exchange = producer.to("object-storage:files?operation=copy&key=source.txt")
            .withHeader(ObjectStorageConstants.DESTINATION_KEY, "../copied.txt")
            .send();

        assertInstanceOf(IllegalArgumentException.class, exchange.getException());
    }

    @Test
    void keysWithDotsInTheirNamesAreAllowed() {
        Exchange exchange = producer.to("object-storage:files?key=reports/2026..12/.hidden..txt").withBody("data").send();

        assertNull(exchange.getException());
    }

    @Test
    void metadataValuesAreStrings() {
        producer.to("object-storage:recording?key=meta.txt")
            .withHeader(ObjectStorageConstants.METADATA, Map.of("count", 3, "owner", "alice"))
            .withBody("data")
            .send();

        assertEquals(Map.of("count", "3", "owner", "alice"), recording.metadata);
    }

    @Test
    void metadataWithControlCharactersIsRejected() {
        Exchange exchange = producer.to("object-storage:recording?key=meta.txt")
            .withHeader(ObjectStorageConstants.METADATA, Map.of("owner", "alice\r\nX-Injected: 1"))
            .withBody("data")
            .send();

        assertInstanceOf(IllegalArgumentException.class, exchange.getException());
        assertNull(recording.metadata);
    }

    @Test
    void aFileIsStreamedWithItsSize(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("large.bin");
        Files.write(file, new byte[64 * 1024]);

        for (Object body : new Object[] {file, file.toFile()}) {
            recording.reset();
            Exchange exchange = producer.to("object-storage:recording?key=large.bin").withBody(body).send();

            assertNull(exchange.getException());
            assertEquals(Optional.of(64L * 1024), recording.contentSize);
            assertFalse(recording.streamType.isAssignableFrom(ByteArrayInputStream.class), "streamed from " + recording.streamType);
            assertEquals(64 * 1024, recording.uploaded.length);
        }
    }

    @Test
    void retrievedObjectsCanBeStreamed() {
        Exchange exchange = producer.to("object-storage:recording?operation=get&key=stream.txt&streaming=true").send();

        assertNull(exchange.getException());
        assertTrue(recording.closed.get(), "the stream is closed when the exchange completes");
        InputStream body = assertInstanceOf(InputStream.class, exchange.getMessage().getBody());
        assertTrue(body instanceof TrackingInputStream);
    }

    @Test
    void theHeadersOfAnObjectRetrievedBeforeAreCleared() {
        // the headers of an object that the exchange retrieved before, which this object has none of
        Exchange exchange = producer.to("object-storage:recording?operation=get&key=stream.txt")
            .withHeader(ObjectStorageConstants.CONTENT_TYPE, "text/csv")
            .withHeader(ObjectStorageConstants.METADATA, Map.of("owner", "alice"))
            .send();

        assertNull(exchange.getMessage().getHeader(ObjectStorageConstants.CONTENT_TYPE));
        assertNull(exchange.getMessage().getHeader(ObjectStorageConstants.METADATA));

        Exchange missing = producer.to("object-storage:files?operation=get&key=missing.txt")
            .withHeader(ObjectStorageConstants.CONTENT_TYPE, "text/csv")
            .withHeader(ObjectStorageConstants.METADATA, Map.of("owner", "alice"))
            .send();

        assertNull(missing.getException());
        assertNull(missing.getMessage().getBody());
        assertNull(missing.getMessage().getHeader(ObjectStorageConstants.CONTENT_TYPE));
        assertNull(missing.getMessage().getHeader(ObjectStorageConstants.METADATA));
    }

    @Test
    void retrievedObjectsAreBytesByDefault() {
        Exchange exchange = producer.to("object-storage:recording?operation=get&key=stream.txt").send();

        assertEquals("content", new String(exchange.getMessage().getBody(byte[].class), StandardCharsets.UTF_8));
        assertTrue(recording.closed.get());
    }

    /**
     * An input stream that records whether it is closed.
     */
    static final class TrackingInputStream extends ByteArrayInputStream {

        private final AtomicBoolean closed;

        TrackingInputStream(byte[] bytes, AtomicBoolean closed) {
            super(bytes);
            this.closed = closed;
        }

        @Override
        public void close() throws IOException {
            closed.set(true);
            super.close();
        }
    }

    /**
     * Object storage operations that record the uploads.
     */
    @Singleton
    @Named("recording")
    @Requires(property = "spec.name", value = "ObjectStorageProducerTest")
    static class RecordingOperations implements ObjectStorageOperations<Object, Object, Object> {

        volatile Optional<Long> contentSize;
        volatile Class<?> streamType;
        volatile byte[] uploaded;
        volatile Map<String, String> metadata;
        final AtomicBoolean closed = new AtomicBoolean();

        void reset() {
            contentSize = null;
            streamType = null;
            uploaded = null;
            metadata = null;
            closed.set(false);
        }

        @Override
        public UploadResponse<Object> upload(UploadRequest request) {
            contentSize = request.getContentSize();
            metadata = request.getMetadata().isEmpty() ? null : request.getMetadata();
            try (InputStream stream = request.getInputStream()) {
                streamType = stream.getClass();
                uploaded = stream.readAllBytes();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            return UploadResponse.of(request.getKey(), "etag", new Object());
        }

        @Override
        public UploadResponse<Object> upload(UploadRequest request, Consumer<Object> requestConsumer) {
            return upload(request);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <E extends ObjectStorageEntry<?>> Optional<E> retrieve(String key) {
            TrackingInputStream stream = new TrackingInputStream("content".getBytes(StandardCharsets.UTF_8), closed);
            ObjectStorageEntry<Object> entry = new ObjectStorageEntry<>() {
                @Override
                public String getKey() {
                    return key;
                }

                @Override
                public InputStream getInputStream() {
                    return stream;
                }

                @Override
                public Object getNativeEntry() {
                    return stream;
                }
            };
            return Optional.of((E) entry);
        }

        @Override
        public Object delete(String key) {
            return key;
        }
    }
}
