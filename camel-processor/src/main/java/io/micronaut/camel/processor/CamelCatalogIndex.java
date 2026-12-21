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
import org.apache.camel.catalog.DefaultCamelCatalog;
import org.apache.camel.tooling.model.ArtifactModel;
import org.apache.camel.tooling.model.MainModel;
import org.jspecify.annotations.Nullable;

import java.lang.ref.SoftReference;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The parts of the Camel catalog that the processor reads, shared by the compilations of a JVM, such
 * as a Gradle daemon that compiles many modules: the catalog is loaded once, and the metadata of an
 * extension or of camel-main is parsed once, when it is first read. The garbage collector can reclaim
 * the index when memory is short; it is then loaded again.
 *
 * <p>The index is thread safe: compilations can run in parallel.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class CamelCatalogIndex {

    private static final Object LOCK = new Object();
    private static SoftReference<CamelCatalogIndex> cached = new SoftReference<>(null);

    // the catalog is not thread safe: it is only used while holding the monitor of this index
    private final CamelCatalog catalog;
    private final Map<CamelKind, Set<String>> names = new EnumMap<>(CamelKind.class);
    private final Map<CamelKind, Map<String, Optional<ArtifactModel<?>>>> models = new EnumMap<>(CamelKind.class);
    private @Nullable MainModel mainModel;
    private @Nullable Map<String, List<MainModel.MainOptionModel>> mainGroups;
    private @Nullable Map<String, String> mainGroupDescriptions;

    private CamelCatalogIndex(CamelCatalog catalog) {
        this.catalog = catalog;
    }

    /**
     * @return The index of the Camel catalog of the classpath of the processor
     */
    static CamelCatalogIndex get() {
        synchronized (LOCK) {
            CamelCatalogIndex index = cached.get();
            if (index == null) {
                index = new CamelCatalogIndex(new DefaultCamelCatalog(true));
                cached = new SoftReference<>(index);
            }
            return index;
        }
    }

    /**
     * @param kind The kind of extension
     * @return The names of the extensions of that kind, in catalog order
     */
    synchronized Set<String> names(CamelKind kind) {
        return names.computeIfAbsent(kind, k -> Collections.unmodifiableSet(new LinkedHashSet<>(k.names(catalog))));
    }

    // the models of the kinds of extension have different option types, so they share no type without a wildcard
    /**
     * @param kind The kind of extension
     * @param name The name of the extension
     * @return The metadata of the extension, or {@code null} when the catalog has none. It is shared: do not modify it
     */
    @SuppressWarnings("java:S1452")
    synchronized @Nullable ArtifactModel<?> model(CamelKind kind, String name) {
        return models.computeIfAbsent(kind, k -> new HashMap<>())
            .computeIfAbsent(name, n -> Optional.ofNullable(kind.model(catalog, n)))
            .orElse(null);
    }

    /**
     * @return The camel-main metadata. It is shared: do not modify it
     */
    synchronized MainModel mainModel() {
        if (mainModel == null) {
            mainModel = catalog.mainModel();
        }
        return mainModel;
    }

    /**
     * @return The camel-main options by group, see {@link CamelConfigVisitor#mainGroups(MainModel)}
     */
    synchronized Map<String, List<MainModel.MainOptionModel>> mainGroups() {
        if (mainGroups == null) {
            mainGroups = Collections.unmodifiableMap(CamelConfigVisitor.mainGroups(mainModel()));
        }
        return mainGroups;
    }

    /**
     * @param group A camel-main group
     * @return The description of the group, or {@code null} when the metadata does not declare the group
     */
    synchronized @Nullable String mainGroupDescription(String group) {
        if (mainGroupDescriptions == null) {
            Map<String, String> descriptions = new LinkedHashMap<>();
            for (MainModel.MainGroupModel groupModel : mainModel().getGroups()) {
                if (groupModel.getName() != null && groupModel.getDescription() != null) {
                    descriptions.putIfAbsent(groupModel.getName(), groupModel.getDescription());
                }
            }
            mainGroupDescriptions = descriptions;
        }
        return mainGroupDescriptions.get(group);
    }
}
