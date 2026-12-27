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

import io.micronaut.objectstorage.ObjectStorageEntry;
import io.micronaut.objectstorage.ObjectStorageOperations;
import io.micronaut.objectstorage.request.UploadRequest;
import io.micronaut.objectstorage.response.UploadResponse;
import org.apache.camel.Exchange;
import org.apache.camel.InvalidPayloadException;
import org.apache.camel.Message;
import org.apache.camel.WrappedFile;
import org.apache.camel.support.DefaultProducer;
import org.apache.camel.support.SynchronizationAdapter;
import org.apache.camel.util.IOHelper;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Performs the operation of an {@code object-storage} endpoint.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class ObjectStorageProducer extends DefaultProducer {

    private final Supplier<ObjectStorageOperations<?, ?, ?>> operationsSupplier;

    /**
     * @param endpoint           The endpoint
     * @param operationsSupplier The object storage operations of the endpoint
     */
    ObjectStorageProducer(ObjectStorageEndpoint endpoint, Supplier<ObjectStorageOperations<?, ?, ?>> operationsSupplier) {
        super(endpoint);
        this.operationsSupplier = operationsSupplier;
    }

    @Override
    public ObjectStorageEndpoint getEndpoint() {
        return (ObjectStorageEndpoint) super.getEndpoint();
    }

    @Override
    public void process(Exchange exchange) throws Exception {
        Message message = exchange.getMessage();
        ObjectStorageOperations<?, ?, ?> operations = operationsSupplier.get();
        switch (operation(message)) {
            case UPLOAD -> upload(operations, message);
            case RETRIEVE -> retrieve(operations, exchange);
            case DELETE -> operations.delete(key(message));
            case EXISTS -> message.setBody(operations.exists(key(message)));
            case LIST -> message.setBody(operations.listObjects());
            case COPY -> operations.copy(key(message), destinationKey(message));
            default -> throw new IllegalStateException("Unsupported operation");
        }
    }

    private ObjectStorageOperation operation(Message message) {
        Object header = message.getHeader(ObjectStorageConstants.OPERATION);
        if (header instanceof ObjectStorageOperation operation) {
            return operation;
        }
        if (header != null) {
            return ObjectStorageOperation.parse(header.toString());
        }
        return getEndpoint().getOperation();
    }

    private String key(Message message) {
        String key = message.getHeader(ObjectStorageConstants.KEY, String.class);
        if (key == null) {
            key = getEndpoint().getKey();
        }
        if (key == null) {
            key = message.getHeader(Exchange.FILE_NAME, String.class);
        }
        if (key == null) {
            throw new IllegalArgumentException("No object key: set the " + ObjectStorageConstants.KEY
                + " header, the key option or the " + Exchange.FILE_NAME + " header");
        }
        return ObjectKeys.check(key);
    }

    private static String destinationKey(Message message) {
        String key = message.getHeader(ObjectStorageConstants.DESTINATION_KEY, String.class);
        if (key == null) {
            throw new IllegalArgumentException("No destination key: set the " + ObjectStorageConstants.DESTINATION_KEY + " header");
        }
        return ObjectKeys.check(key);
    }

    private void upload(ObjectStorageOperations<?, ?, ?> operations, Message message)
        throws IOException, InvalidPayloadException {
        String key = key(message);
        String contentType = message.getHeader(ObjectStorageConstants.CONTENT_TYPE, String.class);
        if (contentType == null) {
            contentType = message.getHeader(Exchange.CONTENT_TYPE, String.class);
        }
        Map<String, String> metadata = ObjectKeys.metadata(message.getHeader(ObjectStorageConstants.METADATA));
        Path file = file(message.getBody());
        UploadResponse<?> response;
        if (file != null) {
            // a file is streamed from the disk, with its size, instead of being read into memory
            try (InputStream stream = Files.newInputStream(file)) {
                UploadRequest request = contentType == null
                    ? UploadRequest.fromInputStream(stream, key, Files.size(file))
                    : UploadRequest.fromInputStream(stream, key, contentType, Files.size(file));
                response = operations.upload(withMetadata(request, metadata));
            }
        } else {
            byte[] bytes = message.getMandatoryBody(byte[].class);
            UploadRequest request = contentType == null
                ? UploadRequest.fromBytes(bytes, key)
                : UploadRequest.fromBytes(bytes, key, contentType);
            response = operations.upload(withMetadata(request, metadata));
        }
        message.setHeader(ObjectStorageConstants.KEY, response.getKey());
        message.setHeader(ObjectStorageConstants.E_TAG, response.getETag());
    }

    private static UploadRequest withMetadata(UploadRequest request, Map<String, String> metadata) {
        if (!metadata.isEmpty()) {
            request.setMetadata(metadata);
        }
        return request;
    }

    /**
     * @param body The body of the message
     * @return The file of a body that is a file, such as the body of the {@code file} consumer, if any
     */
    private static @Nullable Path file(@Nullable Object body) {
        Object value = body instanceof WrappedFile<?> wrapped ? wrapped.getFile() : body;
        Path path = switch (value) {
            case Path p -> p;
            case File f -> f.toPath();
            case null, default -> null;
        };
        return path != null && Files.isRegularFile(path) ? path : null;
    }

    private void retrieve(ObjectStorageOperations<?, ?, ?> operations, Exchange exchange) throws IOException {
        Message message = exchange.getMessage();
        Optional<ObjectStorageEntry<?>> entry = operations.retrieve(key(message));
        // the headers describe the retrieved object only: not an object that the exchange retrieved before
        message.removeHeader(ObjectStorageConstants.CONTENT_TYPE);
        message.removeHeader(ObjectStorageConstants.METADATA);
        if (entry.isEmpty()) {
            message.setBody(null);
            return;
        }
        ObjectStorageEntry<?> object = entry.get();
        if (getEndpoint().isStreaming()) {
            InputStream stream = object.getInputStream();
            // the route reads the stream; it is closed when the exchange completes
            exchange.getExchangeExtension().addOnCompletion(new SynchronizationAdapter() {
                @Override
                public void onDone(Exchange done) {
                    IOHelper.close(stream);
                }
            });
            message.setBody(stream);
        } else {
            try (InputStream stream = object.getInputStream()) {
                message.setBody(stream.readAllBytes());
            }
        }
        object.getContentType().ifPresent(type -> message.setHeader(ObjectStorageConstants.CONTENT_TYPE, type));
        Map<String, String> metadata = object.getMetadata();
        if (!metadata.isEmpty()) {
            message.setHeader(ObjectStorageConstants.METADATA, Collections.unmodifiableMap(new LinkedHashMap<>(metadata)));
        }
    }
}
