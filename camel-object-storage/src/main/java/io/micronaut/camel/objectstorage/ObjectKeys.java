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

import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Validates the keys and the metadata that routes pass to the object storage, which may come from message
 * headers set by the senders of messages, such as the {@code CamelFileName} header.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class ObjectKeys {

    private ObjectKeys() {
    }

    /**
     * Checks an object key: it must not be blank, contain control characters such as NUL, start with a slash or a
     * Windows drive, such as {@code C:}, or have a segment of only dots and spaces, such as {@code ..} or
     * {@code ". ."}, which Windows reduces to {@code .} or {@code ..} by removing the trailing dots and spaces.
     * These would address a file outside the storage of the local file system provider.
     *
     * @param key The key
     * @return The key
     * @throws IllegalArgumentException if the key is not allowed
     */
    static String check(String key) {
        if (key.isBlank()) {
            throw new IllegalArgumentException("The object key must not be blank");
        }
        for (int i = 0; i < key.length(); i++) {
            if (Character.isISOControl(key.charAt(i))) {
                throw new IllegalArgumentException("The object key must not contain control characters: " + printable(key));
            }
        }
        if (key.startsWith("/") || key.startsWith("\\")) {
            throw new IllegalArgumentException("The object key must not start with a slash: " + key);
        }
        if (key.length() >= 2 && key.charAt(1) == ':' && isAsciiLetter(key.charAt(0))) {
            // an absolute or drive-relative path on Windows, which Path.resolve does not resolve under the storage
            throw new IllegalArgumentException("The object key must not start with a drive: " + key);
        }
        for (String segment : key.split("[/\\\\]")) {
            if (!segment.isEmpty() && onlyDotsAndSpaces(segment)) {
                throw new IllegalArgumentException("The object key must not have a '" + segment + "' segment: " + key);
            }
        }
        return key;
    }

    /**
     * Reads the metadata of an upload from the {@code CamelObjectStorageMetadata} header.
     *
     * @param header The value of the header
     * @return The metadata, with string names and values
     * @throws IllegalArgumentException if the header is not a map, or a name or value has control characters
     */
    static Map<String, String> metadata(@Nullable Object header) {
        if (header == null) {
            return Map.of();
        }
        if (!(header instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("The " + ObjectStorageConstants.METADATA + " header must be a Map, not "
                + header.getClass().getName());
        }
        Map<String, String> metadata = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            String name = entry.getKey().toString();
            String value = entry.getValue().toString();
            if (name.isBlank() || hasControlCharacter(name) || hasControlCharacter(value)) {
                throw new IllegalArgumentException("Invalid object metadata: " + printable(name));
            }
            metadata.put(name, value);
        }
        return Collections.unmodifiableMap(metadata);
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean onlyDotsAndSpaces(String segment) {
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (c != '.' && c != ' ') {
                return false;
            }
        }
        return segment.indexOf('.') >= 0;
    }

    private static boolean hasControlCharacter(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isISOControl(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static String printable(String text) {
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isISOControl(c)) {
                result.append(String.format("\\u%04x", (int) c));
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }
}
