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
package io.micronaut.camel.processor;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Naming and documentation helpers for the generated types.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class Names {

    /**
     * Text that an inline code tag shows as it is.
     */
    private static final Pattern SAFE_CODE = Pattern.compile("[^{}\\\\@*\\r\\n]*");

    private Names() {
    }

    /**
     * Converts a Camel name, such as {@code aws2-s3} or {@code camel.vault.springConfig}, into an upper
     * camel case type name, such as {@code Aws2S3} or {@code CamelVaultSpringConfig}.
     *
     * @param name The name
     * @return The type name
     */
    static String typeName(String name) {
        StringBuilder result = new StringBuilder();
        for (String part : name.split("[^A-Za-z0-9]+")) {
            if (!part.isEmpty()) {
                result.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
        }
        if (result.isEmpty() || !Character.isJavaIdentifierStart(result.charAt(0))) {
            result.insert(0, '_');
        }
        return result.toString();
    }

    /**
     * Converts a camel case configuration prefix, such as {@code camel.vault.springConfig}, to kebab
     * case, such as {@code camel.vault.spring-config}.
     *
     * @param prefix The prefix
     * @return The kebab case prefix
     */
    static String kebabPrefix(String prefix) {
        List<String> parts = new ArrayList<>();
        for (String part : prefix.split("\\.")) {
            parts.add(NameUtils.hyphenate(part).toLowerCase(Locale.ENGLISH));
        }
        return String.join(".", parts);
    }

    /**
     * Escapes Camel's plain text descriptions for Javadoc. The text can never end the Javadoc comment,
     * start a Javadoc tag or form a Unicode escape, which the compiler translates before it reads the
     * comment: every backslash becomes the character reference of a backslash, so the Unicode escape of an
     * asterisk cannot close the comment.
     *
     * @param text The text
     * @return The escaped text
     */
    static String javadoc(@Nullable String text) {
        return text == null ? "" : escape(text).trim();
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("@", "&#64;")
            .replace("\\", "&#92;")
            .replace("*/", "*&#47;")
            // sourcegen hands Javadoc to JavaPoet as a format string
            .replace("$", "$$");
    }

    /**
     * Formats text of the Camel catalog, such as a name or a default value, as code in Javadoc: as an
     * inline {@code {@code}} tag when the tag shows it as it is, otherwise escaped in a {@code <code>}
     * element, since braces, backslashes and {@code *}{@code /} cannot be escaped in the tag.
     *
     * @param text The text
     * @return The Javadoc
     */
    static String code(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        if (!text.isBlank() && SAFE_CODE.matcher(text).matches()) {
            return "{@code " + text.replace("$", "$$") + "}";
        }
        return "<code>" + escape(text) + "</code>";
    }
}
