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
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.apache.camel.tooling.model.MainModel;

import javax.lang.model.element.Modifier;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Generates the names of the camel-main options that are maps, from the metadata of camel-main.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class MapOptionsGenerator {

    private static final String SIMPLE_NAME = "CamelMapOptions";

    private MapOptionsGenerator() {
    }

    /**
     * @param packageName The package of the class to generate
     * @param model       The camel-main metadata
     * @param context     The visitor context, to find the types of the options
     * @return The class with the names, in kebab case
     */
    static ClassDef mapOptions(String packageName, MainModel model, VisitorContext context) {
        Set<String> values = new TreeSet<>();
        Set<String> groups = new TreeSet<>();
        for (MainModel.MainOptionModel option : model.getOptions()) {
            String name = option.getName();
            if (name != null && option.getJavaType() != null && option.getJavaType().startsWith(Map.class.getName())) {
                (isGroups(option, context) ? groups : values).add(NameUtils.hyphenate(name, true));
            }
        }
        return ClassDef.builder(packageName + "." + SIMPLE_NAME)
            .addModifiers(Modifier.FINAL)
            .addAnnotation(Internal.class)
            .addJavadoc("The camel-main options that are maps, in kebab case.")
            .addField(names("VALUES", values, "The options whose entries are values: the whole key under the option, which may contain dots, "
                + "is the key of the map."))
            .addField(names("GROUPS", groups, "The options whose entries are groups of options: the first segment after the option is the key "
                + "of the map."))
            .build();
    }

    /**
     * Whether the entries of a map option are groups of options, such as the thread pool profiles of
     * {@code camel.threadpool.config}. The metadata does not have the type of the values, so it is read from the
     * getter of the option. The classes that are not on the classpath are those of the cluster services of other
     * Camel artifacts, whose maps hold values.
     */
    private static boolean isGroups(MainModel.MainOptionModel option, VisitorContext context) {
        String name = option.getName();
        String getter = NameUtils.getterNameFor(name.substring(name.lastIndexOf('.') + 1));
        return option.getSourceType() != null && context.getClassElement(option.getSourceType())
            .flatMap(type -> type.getEnclosedElement(ElementQuery.ALL_METHODS.named(getter).filter(method -> method.getParameters().length == 0)))
            .map(MethodElement::getGenericReturnType)
            .map(MapOptionsGenerator::valueType)
            .filter(type -> !type.getName().startsWith("java."))
            .isPresent();
    }

    private static ClassElement valueType(ClassElement map) {
        return map.getTypeArguments(Map.class).getOrDefault("V", ClassElement.of(Object.class));
    }

    private static FieldDef names(String field, Collection<String> names, String javadoc) {
        ClassTypeDef set = ClassTypeDef.of(Set.class);
        return FieldDef.builder(field, TypeDef.parameterized(Set.class, String.class))
            .addModifiers(Modifier.STATIC, Modifier.FINAL)
            .addJavadoc(javadoc)
            .initializer(set.invokeStatic("of", set, TypeDef.STRING.array().instantiate(names.stream().map(ExpressionDef::constant).toList())))
            .build();
    }
}
