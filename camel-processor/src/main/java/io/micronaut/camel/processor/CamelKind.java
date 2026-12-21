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
import org.apache.camel.catalog.CamelCatalog;
import org.apache.camel.tooling.model.ArtifactModel;
import org.apache.camel.tooling.model.BaseOptionModel;
import org.apache.camel.tooling.model.ComponentModel;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The kinds of Camel extension the catalog describes, mirroring
 * {@code io.micronaut.camel.annotation.CamelConfig.Kind}.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
enum CamelKind {

    COMPONENT("component", "Component", "component"),
    DATAFORMAT("dataformat", "DataFormat", "data format"),
    LANGUAGE("language", "Language", "language");

    private static final String PRE_COMPILE = "preCompile";
    private static final String SINGLE_QUOTES = "singleQuotes";

    /**
     * The options of each language that camel-main can set on the language itself. The catalog
     * describes the attributes of an expression in a route, and camel-main fails on those the language
     * does not have, so only the attributes that match a setter of the language with a simple type are
     * configuration of the language. A language that is not listed has none.
     */
    private static final Map<String, Set<String>> LANGUAGE_OPTIONS = Map.of(
        "bean", Set.of("validate"),
        "java", Set.of(PRE_COMPILE, SINGLE_QUOTES),
        "joor", Set.of(PRE_COMPILE, SINGLE_QUOTES),
        "jsonpath", Set.of("suppressExceptions", "allowSimple", "allowEasyPredicate", "writeAsString", "unpackArray"),
        "wasm", Set.of("module"),
        "xpath", Set.of("saxon", "threadSafety", "logNamespaces", PRE_COMPILE));

    private final String path;
    private final String typeSuffix;
    private final String description;

    CamelKind(String path, String typeSuffix, String description) {
        this.path = path;
        this.typeSuffix = typeSuffix;
        this.description = description;
    }

    /**
     * @return The suffix of the generated type names, such as {@code DataFormat}
     */
    String typeSuffix() {
        return typeSuffix;
    }

    /**
     * @return A description of the kind for documentation, such as {@code data format}
     */
    String description() {
        return description;
    }

    /**
     * @return The configuration group of the kind, such as {@code camel.component}, under which camel-main
     * reads the switch that disables all extensions of the kind
     */
    String group() {
        return "camel." + path;
    }

    /**
     * The configuration prefix of an extension, in kebab case as Micronaut normalizes the prefixes of its
     * configuration metadata and schemas: {@code camel.language.exchange-property} for the
     * {@code exchangeProperty} language.
     *
     * @param name The name of the extension
     * @return The configuration prefix, such as {@code camel.component.kafka}
     */
    String prefix(String name) {
        return Names.kebabPrefix("camel." + path + "." + name);
    }

    /**
     * @param name The name of the extension
     * @return The service file that Camel resolves the extension with, present when it is on the classpath
     */
    String serviceResource(String name) {
        return "classpath:META-INF/services/org/apache/camel/" + path + "/" + name;
    }

    List<String> names(CamelCatalog catalog) {
        return switch (this) {
            case COMPONENT -> catalog.findComponentNames();
            case DATAFORMAT -> catalog.findDataFormatNames();
            case LANGUAGE -> catalog.findLanguageNames();
        };
    }

    // the models of the kinds of extension have different option types, so they share no type without a wildcard
    @SuppressWarnings("java:S1452")
    ArtifactModel<?> model(CamelCatalog catalog, String name) {
        return switch (this) {
            case COMPONENT -> catalog.componentModel(name);
            case DATAFORMAT -> catalog.dataFormatModel(name);
            case LANGUAGE -> catalog.languageModel(name);
        };
    }

    /**
     * @param model The model of the extension
     * @return The options set on the extension itself, not on its endpoints
     */
    List<BaseOptionModel> options(ArtifactModel<?> model) {
        if (model instanceof ComponentModel componentModel) {
            return Collections.unmodifiableList(componentModel.getComponentOptions());
        }
        if (this == LANGUAGE) {
            Set<String> languageOptions = LANGUAGE_OPTIONS.getOrDefault(model.getName(), Set.of());
            return model.getOptions().stream()
                .filter(option -> languageOptions.contains(option.getName()))
                .map(BaseOptionModel.class::cast)
                .toList();
        }
        return model.getOptions().stream()
            .filter(option -> !"id".equals(option.getName()))
            .map(BaseOptionModel.class::cast)
            .toList();
    }
}
