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

import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.generator.SourceGenerator;
import io.micronaut.sourcegen.generator.SourceGenerators;
import io.micronaut.sourcegen.model.ObjectDef;
import org.apache.camel.tooling.model.ArtifactModel;
import org.apache.camel.tooling.model.MainModel;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Generates code from the Camel catalog for classes annotated with
 * {@code io.micronaut.camel.annotation.CamelConfig}:
 *
 * <ul>
 *     <li>a requirement annotation per component, data format or language, such as
 *     {@code @RequiresCamelKafka}</li>
 *     <li>{@code @ConfigurationProperties} per component, data format or language, such as
 *     {@code KafkaComponentConfiguration} for {@code camel.component.kafka}</li>
 *     <li>{@code @ConfigurationProperties} per camel-main configuration group, such as
 *     {@code CamelMainConfiguration} for {@code camel.main}</li>
 * </ul>
 *
 * <p>The generated configuration documents the Camel options, for IDEs and the configuration
 * reference. Camel itself still applies the options at runtime, with camel-main.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class CamelConfigVisitor implements TypeElementVisitor<Object, Object> {

    static final String CAMEL_CONFIG = "io.micronaut.camel.annotation.CamelConfig";

    @Override
    public Set<String> getSupportedAnnotationNames() {
        return Set.of(CAMEL_CONFIG);
    }

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        AnnotationValue<Annotation> config = element.getAnnotation(CAMEL_CONFIG);
        if (config == null) {
            return;
        }
        SourceGenerator generator = SourceGenerators.findByLanguage(context.getLanguage()).orElse(null);
        if (generator == null) {
            return;
        }
        String packageName = element.getPackageName();
        String[] include = config.stringValues("include");
        Predicate<String> excluded = matching(config.stringValues("exclude"));
        CamelCatalogIndex index = CamelCatalogIndex.get();

        // by name, to report two extensions or groups that map to the same type
        Map<String, String> generated = new LinkedHashMap<>();
        List<ObjectDef> objectDefs = new ArrayList<>();
        for (CamelKind kind : kinds(element, config, "requirements")) {
            for (String name : names(index, kind, include, excluded)) {
                ArtifactModel<?> model = model(element, context, index, kind, name);
                if (model != null) {
                    add(element, generated, objectDefs, RequirementGenerator.requirement(packageName, kind, model),
                        kind.description() + " " + name);
                }
            }
        }
        for (CamelKind kind : kinds(element, config, "configurations")) {
            for (String name : names(index, kind, include, excluded)) {
                ArtifactModel<?> model = model(element, context, index, kind, name);
                if (model != null) {
                    add(element, generated, objectDefs, ConfigurationGenerator.extensionConfiguration(packageName, kind, model, context),
                        kind.description() + " " + name);
                }
            }
        }
        String[] mainGroups = config.stringValues("main");
        if (mainGroups.length > 0) {
            Predicate<String> mainIncluded = matching(mainGroups);
            for (Map.Entry<String, List<MainModel.MainOptionModel>> group : index.mainGroups().entrySet()) {
                if (mainIncluded.test(group.getKey())) {
                    add(element, generated, objectDefs, ConfigurationGenerator.mainConfiguration(packageName, group.getKey(),
                        index.mainGroupDescription(group.getKey()), group.getValue()), "camel-main group " + group.getKey());
                }
            }
        }
        for (ObjectDef objectDef : objectDefs) {
            try {
                generator.write(objectDef, context, element);
            } catch (RuntimeException e) {
                throw new ProcessingException(element, "Failed to generate " + objectDef.getName() + ": " + e.getMessage(), e);
            }
        }
    }

    private static void add(ClassElement element, Map<String, String> generated, List<ObjectDef> objectDefs, ObjectDef objectDef,
                            String source) {
        String previous = generated.putIfAbsent(objectDef.getName(), source);
        if (previous != null) {
            throw new ProcessingException(element, "The Camel " + previous + " and " + source + " both generate "
                + objectDef.getName() + ": exclude one of them");
        }
        objectDefs.add(objectDef);
    }

    private static Set<CamelKind> kinds(ClassElement element, AnnotationValue<Annotation> config, String member) {
        Set<CamelKind> kinds = EnumSet.noneOf(CamelKind.class);
        for (String kindName : config.stringValues(member)) {
            try {
                kinds.add(CamelKind.valueOf(kindName));
            } catch (IllegalArgumentException e) {
                throw new ProcessingException(element, "Unknown kind of Camel extension in @CamelConfig(" + member + "): " + kindName);
            }
        }
        return kinds;
    }

    /**
     * The names of the extensions of a kind to generate code for. Exact names in {@code include} are
     * looked up directly, instead of matching every name of the catalog.
     */
    private static Collection<String> names(CamelCatalogIndex index, CamelKind kind, String[] include, Predicate<String> excluded) {
        Set<String> names = index.names(kind);
        Collection<String> candidates;
        if (include.length == 0) {
            candidates = names;
        } else if (Arrays.stream(include).noneMatch(pattern -> pattern.contains("*"))) {
            candidates = new LinkedHashSet<>();
            for (String name : include) {
                if (names.contains(name)) {
                    candidates.add(name);
                }
            }
        } else {
            Predicate<String> included = matching(include);
            candidates = names.stream().filter(included).toList();
        }
        return candidates.stream().filter(excluded.negate()).toList();
    }

    private static @Nullable ArtifactModel<?> model(ClassElement element, VisitorContext context, CamelCatalogIndex index, CamelKind kind,
                                                    String name) {
        ArtifactModel<?> model = index.model(kind, name);
        if (model == null || model.getName() == null) {
            context.warn("The Camel catalog lists the " + kind.description() + " " + name + " without its metadata: skipped", element);
            return null;
        }
        return model;
    }

    /**
     * Groups the camel-main options by their prefix, the option name up to its last dot. Not every
     * prefix is declared as a group in the metadata, and options without a prefix are skipped.
     *
     * @param mainModel The camel-main metadata
     * @return The options by group
     */
    static Map<String, List<MainModel.MainOptionModel>> mainGroups(MainModel mainModel) {
        Map<String, List<MainModel.MainOptionModel>> groups = new LinkedHashMap<>();
        for (MainModel.MainOptionModel option : mainModel.getOptions()) {
            String name = option.getName();
            int lastDot = name == null ? -1 : name.lastIndexOf('.');
            if (lastDot <= 0 || lastDot == name.length() - 1) {
                continue;
            }
            groups.computeIfAbsent(name.substring(0, lastDot), g -> new ArrayList<>()).add(option);
        }
        return groups;
    }

    private static Predicate<String> matching(String[] patterns) {
        if (patterns.length == 0) {
            return name -> false;
        }
        Pattern pattern = Pattern.compile(Arrays.stream(patterns)
            .map(p -> Arrays.stream(p.split("\\*", -1)).map(Pattern::quote).collect(Collectors.joining(".*")))
            .collect(Collectors.joining("|")));
        return name -> pattern.matcher(name).matches();
    }
}
