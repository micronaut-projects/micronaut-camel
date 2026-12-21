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
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Generates a type converter loader bean for a class annotated with Camel's {@code @Converter}, in
 * place of the loader that camel-package-maven-plugin generates for Maven builds. Like that loader,
 * it registers a converter per method annotated with {@code @Converter} that takes the value, and
 * optionally the exchange, from the type of the value to the return type, honouring
 * {@code allowNull}: Camel then picks the converter for the source and target types, including
 * their subtypes and supertypes.
 *
 * <p>The instance methods of a class that is a bean, such as a {@code @Singleton}, are called on the
 * bean, which the loader injects: the loader requires the bean, so the requirements of the class,
 * such as {@code @Requires}, apply to its converters. Other classes are instantiated with their
 * no-argument constructor.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class ConverterGenerator {

    static final String TYPE_CONVERTER_LOADER = "org.apache.camel.spi.TypeConverterLoader";

    private static final ClassTypeDef LOADER = ClassTypeDef.of("io.micronaut.camel.convert.GeneratedTypeConverterLoader");
    private static final ClassTypeDef CAMEL_INTERNAL = ClassTypeDef.of("io.micronaut.camel.registry.CamelInternal");
    private static final ClassTypeDef REGISTRY = ClassTypeDef.of("org.apache.camel.spi.TypeConverterRegistry");
    private static final String EXCHANGE_NAME = "org.apache.camel.Exchange";
    private static final ClassTypeDef EXCHANGE = ClassTypeDef.of(EXCHANGE_NAME);
    private static final String INJECT = "jakarta.inject.Inject";

    private ConverterGenerator() {
    }

    static Optional<ClassDef> converterLoader(ClassElement element, VisitorContext context) {
        List<MethodElement> methods = converterMethods(element, context);
        if (methods.isEmpty() || !canLoad(element, methods, context)) {
            return Optional.empty();
        }
        ClassTypeDef owner = InjectionFactoryGenerator.rawType(element);
        boolean bean = isBean(element);
        String packageName = element.getPackageName();
        String simpleName = InjectionFactoryGenerator.generatedName(element, "TypeConverterLoader");
        ClassDef.ClassDefBuilder builder = ClassDef.builder((packageName.isEmpty() ? "" : packageName + ".") + simpleName)
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .superclass(LOADER)
            .addAnnotation(Singleton.class)
            // only a TypeConverterLoader: not a candidate for any other type, and not in Camel's registry
            .addAnnotation(AnnotationDef.builder(Bean.class)
                .addMember("typed", InjectionFactoryGenerator.classValue(ClassTypeDef.of(TYPE_CONVERTER_LOADER), context.getLanguage()))
                .build())
            .addAnnotation(CAMEL_INTERNAL)
            .addAnnotation(Internal.class)
            .addJavadoc("Loads the type converters of {@link " + element.getName().replace('$', '.') + "} into Camel.");
        if (bean) {
            // the loader injects the bean: it exists when the bean does, so the requirements of the bean apply
            builder.addAnnotation(AnnotationDef.builder(Requires.class)
                .addMember("beans", InjectionFactoryGenerator.classValue(owner, context.getLanguage()))
                .build());
        }
        FieldDef converters = null;
        if (methods.stream().anyMatch(m -> !m.isStatic())) {
            FieldDef.FieldDefBuilder field = FieldDef.builder("converters", owner)
                .addModifiers(Modifier.PRIVATE, Modifier.FINAL);
            if (bean) {
                converters = field.build();
                builder.addField(converters);
                builder.addAllFieldsConstructor(Modifier.PUBLIC);
            } else {
                converters = field.initializer(owner.instantiate()).build();
                builder.addField(converters);
            }
        }
        return Optional.of(builder
            .addMethod(loadMethod(methods, converters, context))
            .addMethod(convertMethod(owner, methods, converters, context))
            .build());
    }

    /**
     * @param element A {@code @Converter} class
     * @param context The visitor context
     * @return Its converter methods that the loader can call, reporting the others
     */
    private static List<MethodElement> converterMethods(ClassElement element, VisitorContext context) {
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS
            .onlyDeclared()
            .annotated(metadata -> metadata.hasDeclaredAnnotation(CamelAnnotationsVisitor.CONVERTER)))) {
            ParameterElement[] parameters = method.getParameters();
            if (method.booleanValue(CamelAnnotationsVisitor.CONVERTER, "fallback").orElse(false)) {
                context.warn("Fallback converters are not supported: register a TypeConverter with the TypeConverterRegistry", method);
            } else if (!method.getReturnType().isVoid() && method.isPublic()
                && (parameters.length == 1 || parameters.length == 2 && isExchange(parameters[1]))) {
                methods.add(method);
            } else {
                context.fail("A @Converter method must be public, return a value, and take the value to convert and optionally the Exchange", method);
            }
        }
        return methods;
    }

    /**
     * @param element A {@code @Converter} class
     * @param methods Its converter methods
     * @param context The visitor context
     * @return Whether the generated loader can call the methods, reporting why not
     */
    private static boolean canLoad(ClassElement element, List<MethodElement> methods, VisitorContext context) {
        if (!CamelAnnotationsVisitor.isAccessible(element, context)) {
            context.fail("A @Converter class must not be private: the generated type converter loader cannot use it", element);
            return false;
        }
        if (methods.stream().anyMatch(m -> !m.isStatic()) && !isBean(element) && !hasNoArgsConstructor(element)) {
            context.fail("The @Converter class has instance converter methods: make it a bean, such as a @Singleton, or give it "
                + "a public constructor without arguments", element);
            return false;
        }
        return true;
    }

    /**
     * @return The method of the loader that registers the converter methods
     */
    private static MethodDef loadMethod(List<MethodElement> methods, @Nullable FieldDef converters, VisitorContext context) {
        return MethodDef.builder("load")
            .addModifiers(Modifier.PUBLIC)
            .overrides()
            .addParameter("registry", REGISTRY)
            .build((aThis, params) -> {
                List<StatementDef> statements = new ArrayList<>();
                if (converters != null) {
                    // as Camel's loaders do: a CamelContextAware converter gets the context before it converts
                    statements.add(LOADER.invokeStatic("initialize", TypeDef.VOID, aThis.field(converters), params.get(0)));
                }
                for (int i = 0; i < methods.size(); i++) {
                    MethodElement method = methods.get(i);
                    boolean allowNull = method.booleanValue(CamelAnnotationsVisitor.CONVERTER, "allowNull").orElse(false);
                    statements.add(aThis.invoke(requiresExchange(method, context) ? "addExchangeConverter" : "addConverter", TypeDef.VOID, params.get(0),
                        classOf(method.getParameters()[0].getType()),
                        classOf(method.getReturnType()),
                        ExpressionDef.constant(allowNull),
                        ExpressionDef.constant(i)));
                }
                return StatementDef.multi(statements);
            });
    }

    /**
     * @return The method of the loader that calls a converter method by its index
     */
    private static MethodDef convertMethod(ClassTypeDef owner, List<MethodElement> methods, @Nullable FieldDef converters,
                                           VisitorContext context) {
        return MethodDef.builder("convert")
            .addModifiers(Modifier.PROTECTED)
            .overrides()
            .addParameter("index", TypeDef.Primitive.INT)
            .addParameter("exchange", EXCHANGE.makeNullable())
            .addParameter("value", TypeDef.OBJECT)
            .addThrows(TypeDef.of(Exception.class))
            .returns(TypeDef.OBJECT.makeNullable())
            .build((aThis, params) -> {
                List<StatementDef> statements = new ArrayList<>();
                for (int i = 0; i < methods.size(); i++) {
                    MethodElement method = methods.get(i);
                    List<ExpressionDef> arguments = new ArrayList<>();
                    arguments.add(params.get(2).cast(boxed(typeOf(method.getParameters()[0].getType()))));
                    if (method.getParameters().length == 2) {
                        // registered so that it is only called with an exchange
                        arguments.add(requiresExchange(method, context) ? params.get(1).cast(EXCHANGE) : params.get(1));
                    }
                    TypeDef returnType = typeOf(method.getReturnType());
                    ExpressionDef call = method.isStatic() || converters == null
                        ? owner.invokeStatic(method.getName(), returnType, arguments)
                        : aThis.field(converters).invoke(method.getName(), returnType, arguments);
                    statements.add(params.get(0).compare(ExpressionDef.ComparisonOperation.OpType.EQUAL_TO, ExpressionDef.constant(i))
                        .doIf(call.returning()));
                }
                statements.add(ExpressionDef.nullValue().returning());
                return StatementDef.multi(statements);
            });
    }

    /**
     * @param method  A converter method
     * @param context The visitor context
     * @return Whether it needs the exchange: a Kotlin function whose exchange parameter is not nullable, which the
     * loader does not call without an exchange
     */
    private static boolean requiresExchange(MethodElement method, VisitorContext context) {
        ParameterElement[] parameters = method.getParameters();
        return parameters.length == 2 && context.getLanguage() == VisitorContext.Language.KOTLIN && !parameters[1].isNullable();
    }

    /**
     * @param parameter The second parameter of a {@code @Converter} method
     * @return Whether it takes the Exchange that the generated call passes: not a subtype, nor an array, whose
     * dimensions Micronaut keeps apart from the name of its type
     */
    private static boolean isExchange(ParameterElement parameter) {
        ClassElement type = parameter.getType();
        return !type.isArray() && EXCHANGE_NAME.equals(type.getName());
    }

    /**
     * @param element A {@code @Converter} class
     * @return Whether it is a bean, whose instance the loader injects
     */
    private static boolean isBean(ClassElement element) {
        return element.hasStereotype("jakarta.inject.Scope")
            || element.hasStereotype(Bean.class)
            || element.hasDeclaredAnnotation(CamelAnnotationsVisitor.BIND_TO_REGISTRY)
            || element.getPrimaryConstructor().map(constructor -> constructor.hasAnnotation(INJECT)).orElse(false);
    }

    private static boolean hasNoArgsConstructor(ClassElement element) {
        return !element.isAbstract() && element.getDefaultConstructor()
            .map(constructor -> !constructor.isPrivate() && constructor.getParameters().length == 0)
            .orElse(false);
    }

    /**
     * @param type A type
     * @return Its type definition, raw, with all its array dimensions
     */
    static TypeDef typeOf(ClassElement type) {
        if (type.isArray()) {
            return typeOf(componentType(type)).array(type.getArrayDimensions());
        }
        if (type.isPrimitive()) {
            return TypeDef.primitive(type.getName());
        }
        return InjectionFactoryGenerator.rawType(type);
    }

    private static ClassElement componentType(ClassElement type) {
        ClassElement component = type;
        while (component.isArray()) {
            component = component.fromArray();
        }
        return component;
    }

    /**
     * @param type A type
     * @return Its class: sourcegen writes the class literal of an array type with one dimension only, so the
     * class of a multi-dimensional array type is computed
     */
    private static ExpressionDef classOf(ClassElement type) {
        if (type.getArrayDimensions() > 1) {
            return LOADER.invokeStatic("arrayType", TypeDef.of(Class.class),
                ExpressionDef.constant(typeOf(componentType(type))),
                ExpressionDef.constant(type.getArrayDimensions()));
        }
        return ExpressionDef.constant(boxed(typeOf(type)));
    }

    /**
     * Camel looks converters up by the wrapper of a primitive type, and values are never primitive.
     */
    private static TypeDef boxed(TypeDef type) {
        if (type instanceof TypeDef.Primitive primitive) {
            return primitive.wrapperType();
        }
        return type;
    }
}
