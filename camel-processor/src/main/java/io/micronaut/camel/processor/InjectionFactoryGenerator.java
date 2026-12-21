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

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Secondary;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.TypeDef;

import javax.lang.model.element.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Generates the factory that serves the {@code @EndpointInject} and {@code @Produce} injection points
 * of a class: a prototype bean per injected type, qualified with the {@code @CamelInject} owner of
 * the class, which asks Camel for the value of the injection point.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class InjectionFactoryGenerator {

    private static final ClassTypeDef CAMEL_INJECTIONS = ClassTypeDef.of("io.micronaut.camel.inject.CamelInjections");
    private static final TypeDef INJECTION_POINT = TypeDef.parameterized(ClassTypeDef.of("io.micronaut.inject.InjectionPoint"), TypeDef.wildcard());
    private static final ClassTypeDef CAMEL_CONTEXT = ClassTypeDef.of("org.apache.camel.CamelContext");
    private static final ClassTypeDef CAMEL_INTERNAL = ClassTypeDef.of("io.micronaut.camel.registry.CamelInternal");

    private InjectionFactoryGenerator() {
    }

    /**
     * @param owner The class that declares the injection points
     * @return The simple name of the generated factory
     */
    static String factoryName(ClassElement owner) {
        return generatedName(owner, "CamelInjections");
    }

    /**
     * @param owner  The class that the type is generated for
     * @param suffix The suffix of the name, such as {@code CamelInjections}
     * @return The simple name of a type generated for the class, in its package: the name of the class in the package,
     * with {@code _} written {@code _1} and the separator of a nested class {@code _0}, so that a nested class, such as
     * {@code Shop.Orders}, and a class whose name has an underscore, such as {@code Shop_Orders}, get distinct names
     */
    static String generatedName(ClassElement owner, String suffix) {
        String name = owner.getName().substring(owner.getPackageName().isEmpty() ? 0 : owner.getPackageName().length() + 1);
        StringBuilder generated = new StringBuilder(name.length() + suffix.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '_') {
                generated.append("_1");
            } else if (c == '$' || c == '.') {
                generated.append("_0");
            } else {
                generated.append(c);
            }
        }
        return generated.append(suffix).toString();
    }

    /**
     * @param type The type of an injection point
     * @return A key that is the same for the same type and type arguments, with their array dimensions, which
     * Micronaut keeps apart from the names of the types
     */
    static String typeKey(ClassElement type) {
        String name = type.getName() + "[]".repeat(type.getArrayDimensions());
        Collection<ClassElement> arguments = type.getTypeArguments().values();
        if (arguments.isEmpty() || hasTypeVariables(type)) {
            return name;
        }
        return name + arguments.stream().map(InjectionFactoryGenerator::typeKey).collect(Collectors.joining(",", "<", ">"));
    }

    /**
     * @param type The type of an injection point
     * @return The return type of the factory method that serves it: the type with its type arguments,
     * such as {@code Sender<Order>}, or with wildcards when they refer to type variables or are wildcards:
     * never a raw type, which Kotlin does not have
     */
    static TypeDef beanType(ClassElement type) {
        if (type.getTypeArguments().isEmpty()) {
            return rawType(type);
        }
        if (hasTypeVariables(type)) {
            return TypeDef.parameterized(rawType(type),
                type.getTypeArguments().values().stream().map(argument -> (TypeDef) TypeDef.wildcard()).toList());
        }
        return TypeDef.of(type);
    }

    /**
     * @param type A type
     * @return The type without its type arguments, as in a class literal
     */
    static ClassTypeDef rawType(ClassElement type) {
        // by name: a type definition of the class element keeps its type arguments
        return new ClassTypeDef.ClassName(type.getName(), type.isInner(), false);
    }

    private static boolean hasTypeVariables(ClassElement type) {
        for (ClassElement argument : type.getTypeArguments().values()) {
            if (argument.isGenericPlaceholder() || argument.isWildcard() || hasTypeVariables(argument)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param type     A type
     * @param language The language of the generated source
     * @return The value of an annotation member of type {@code Class} that names the type. sourcegen writes a
     * {@link ClassTypeDef} member value as the simple name of the type, without importing it, so Java gets the
     * {@code class} field of the type instead, and Kotlin the class literal of its qualified name
     */
    static Object classValue(ClassTypeDef type, VisitorContext.Language language) {
        if (language == VisitorContext.Language.KOTLIN) {
            return new KotlinClassLiteral(type.getCanonicalName());
        }
        return type.getStaticField("class", ClassTypeDef.of(Class.class));
    }

    static ClassDef factory(ClassElement owner, Collection<ClassElement> types, VisitorContext.Language language) {
        String packageName = owner.getPackageName();
        ClassDef.ClassDefBuilder builder = ClassDef.builder((packageName.isEmpty() ? "" : packageName + ".") + factoryName(owner))
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .addAnnotation(Factory.class)
            .addAnnotation(Internal.class)
            .addJavadoc("Creates the values that Camel's {@code @EndpointInject} and {@code @Produce} inject into {@link "
                + owner.getName().replace('$', '.') + "}.");
        int index = 0;
        for (ClassElement type : types) {
            ClassTypeDef rawType = rawType(type);
            TypeDef beanType = beanType(type);
            builder.addMethod(MethodDef.builder("inject" + index++)
                .addModifiers(Modifier.PUBLIC)
                .addAnnotation(Prototype.class)
                // not in Camel's registry: Camel looks up endpoints by type, as findByTypeWithName(Endpoint.class) does, and
                // would create this bean without the injection point that names its URI
                .addAnnotation(CAMEL_INTERNAL)
                // only for the qualified injection points: never a candidate for an unqualified one
                .addAnnotation(Secondary.class)
                // exposed as its own type only, so that the bean of a subtype, such as MockEndpoint,
                // is not a second candidate for an injection point of its supertype, such as Endpoint
                .addAnnotation(AnnotationDef.builder(Bean.class).addMember("typed", classValue(rawType, language)).build())
                .addAnnotation(AnnotationDef.builder(ClassTypeDef.of(CamelAnnotationsVisitor.CAMEL_INJECT))
                    .addMember("owner", owner.getName())
                    .build())
                .addParameter("injectionPoint", INJECTION_POINT)
                .addParameter("camelContext", CAMEL_CONTEXT)
                .returns(beanType)
                .build((aThis, params) -> CAMEL_INJECTIONS
                    .invokeStatic("inject", TypeDef.OBJECT, ExpressionDef.constant(rawType), params.get(0), params.get(1))
                    .cast(beanType)
                    .returning()));
        }
        return builder.build();
    }

    /**
     * A Kotlin class literal, which sourcegen writes as it is: its {@link #toString()}.
     *
     * @param name The qualified name of the class
     */
    private record KotlinClassLiteral(String name) {

        private static final Set<String> KEYWORDS = Set.of("as", "break", "class", "continue", "do", "else", "false",
            "for", "fun", "if", "in", "interface", "is", "null", "object", "package", "return", "super", "this", "throw",
            "true", "try", "typealias", "typeof", "val", "var", "when", "while");

        @Override
        public String toString() {
            return Arrays.stream(name.split("\\."))
                .map(part -> KEYWORDS.contains(part) ? "`" + part + "`" : part)
                .collect(Collectors.joining(".")) + "::class";
        }
    }
}
