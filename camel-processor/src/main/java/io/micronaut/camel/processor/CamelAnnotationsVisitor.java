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
import io.micronaut.core.naming.NameUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.generator.SourceGenerator;
import io.micronaut.sourcegen.generator.SourceGenerators;
import io.micronaut.sourcegen.model.ObjectDef;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Writer;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns Camel's annotations on Micronaut beans into Micronaut metadata at compile time, so Camel's
 * reflective bean post-processor is not needed.
 *
 * <ul>
 *     <li>{@code @EndpointInject} and {@code @Produce} become injection points qualified with
 *     {@code @CamelInject}, served by a factory generated for the declaring class</li>
 *     <li>{@code @BeanInject} becomes an injection point qualified with {@code @Named}</li>
 *     <li>{@code @PropertyInject} becomes {@code @Value}</li>
 *     <li>{@code @Consume} methods become executable methods, subscribed when Camel starts</li>
 *     <li>{@code @BindToRegistry} on a class makes it a named singleton</li>
 *     <li>{@code @Converter} classes get a generated type converter loader bean</li>
 * </ul>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class CamelAnnotationsVisitor implements TypeElementVisitor<Object, Object> {

    static final String ENDPOINT_INJECT = "org.apache.camel.EndpointInject";
    static final String PRODUCE = "org.apache.camel.Produce";
    static final String BEAN_INJECT = "org.apache.camel.BeanInject";
    static final String PROPERTY_INJECT = "org.apache.camel.PropertyInject";
    static final String CONSUME = "org.apache.camel.Consume";
    static final String BIND_TO_REGISTRY = "org.apache.camel.BindToRegistry";
    static final String CONVERTER = "org.apache.camel.Converter";

    static final String CAMEL_INJECT = "io.micronaut.camel.inject.CamelInject";
    static final String CAMEL_ENDPOINT = "io.micronaut.camel.inject.CamelEndpoint";
    static final String CAMEL_CONSUME = "io.micronaut.camel.inject.CamelConsume";
    static final String CAMEL_POST_PROCESS = "io.micronaut.camel.inject.CamelPostProcess";
    static final String CAMEL_CONVERTERS = "io.micronaut.camel.convert.CamelConverters";

    private static final String INJECT = "jakarta.inject.Inject";
    private static final String NAMED = "jakarta.inject.Named";
    private static final String SINGLETON = "jakarta.inject.Singleton";
    private static final String VALUE = "io.micronaut.context.annotation.Value";
    private static final String PROPERTY = "io.micronaut.context.annotation.Property";
    private static final String BINDABLE = "io.micronaut.core.bind.annotation.Bindable";
    // the key of a class that Camel uses by reflection, in the native metadata of a class
    private static final String REFLECT = "reflect=";
    // the characters that a Micronaut placeholder reads
    private static final Pattern PLACEHOLDER_SYNTAX = Pattern.compile("[${}:]");

    @Override
    public Set<String> getSupportedAnnotationNames() {
        return Set.of(ENDPOINT_INJECT, PRODUCE, BEAN_INJECT, PROPERTY_INJECT, CONSUME, BIND_TO_REGISTRY, CONVERTER);
    }

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        if (element.hasDeclaredAnnotation(BIND_TO_REGISTRY)) {
            bindToRegistry(element);
        }
        if (context.getLanguage() == VisitorContext.Language.GROOVY) {
            // Groovy compilations cannot add generated sources: Camel handles the annotations at runtime
            writeNativeMetadata(element, markForCamel(element, context), context);
            return;
        }
        if (context.getLanguage() == VisitorContext.Language.PYTHON) {
            visitProperties(element, context);
        }
        if (element.hasDeclaredAnnotation(CONVERTER)) {
            ConverterGenerator.converterLoader(element, context).ifPresent(loader -> write(loader, element, context));
        }
        // the factory is written while the class is visited: KSP elements are not valid once the round ends
        Map<String, ClassElement> types = injectedTypes(element, context);
        if (!types.isEmpty()) {
            for (ClassElement type : types.values()) {
                if (!isAccessible(type, context)) {
                    context.fail("Camel cannot inject " + type.getName() + " into " + element.getName() + " with @EndpointInject or @Produce: "
                        + "the type is not visible to the generated factory of the class, make it public or package-private", element);
                    return;
                }
            }
            write(InjectionFactoryGenerator.factory(element, types.values(), context.getLanguage()), element, context);
        }
        // also for a class with @Consume methods only, which needs no factory
        writeNativeMetadata(element, nativeMetadata(element, types), context);
    }

    /**
     * Makes the attributes of a Python class injection points: they are bean properties, which Micronaut injects
     * through setters.
     *
     * @param element The Python class
     * @param context The visitor context
     */
    private void visitProperties(ClassElement element, VisitorContext context) {
        for (PropertyElement property : element.getBeanProperties()) {
            if (isEndpointInjection(property)) {
                property.annotate(INJECT);
                qualify(property, property, element, context);
            } else if (property.hasDeclaredAnnotation(BEAN_INJECT)) {
                property.annotate(INJECT);
                beanInject(property, property);
            } else if (property.hasDeclaredAnnotation(PROPERTY_INJECT)) {
                propertyInject(property, property, context);
            }
        }
    }

    /**
     * @param type    A type that generated code refers to, from the package of the class it is generated for
     * @param context The visitor context
     * @return Whether the type, its enclosing types and its type arguments are visible there: in Kotlin,
     * public ones only, since the generated code is public
     */
    static boolean isAccessible(ClassElement type, VisitorContext context) {
        boolean kotlin = context.getLanguage() == VisitorContext.Language.KOTLIN;
        for (ClassElement current = type; current != null; current = current.getEnclosingType().orElse(null)) {
            if (current.isPrivate() || kotlin && !current.isPublic() && !current.isPrimitive()) {
                return false;
            }
        }
        for (ClassElement argument : type.getTypeArguments().values()) {
            if (!argument.isGenericPlaceholder() && !argument.isWildcard() && !isAccessible(argument, context)) {
                return false;
            }
        }
        return true;
    }

    /**
     * What a native image needs for a class: the interfaces Camel proxies for {@code @Produce}, and the
     * class itself when Camel invokes its {@code @Consume} methods by reflection.
     */
    private static List<String> nativeMetadata(ClassElement element, Map<String, ClassElement> injectedTypes) {
        List<String> lines = new ArrayList<>(proxies(injectedTypes));
        boolean consumes = !element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()
            .annotated(metadata -> metadata.hasDeclaredAnnotation(CONSUME))).isEmpty();
        if (consumes) {
            lines.add(REFLECT + element.getName());
        }
        return lines;
    }

    /**
     * @return The interfaces, other than Camel's own, that Camel proxies for {@code @Produce} and
     * {@code @EndpointInject}
     */
    private static List<String> proxies(Map<String, ClassElement> injectedTypes) {
        List<String> lines = new ArrayList<>();
        for (ClassElement type : injectedTypes.values()) {
            if (type.isInterface() && !type.getName().startsWith("org.apache.camel.")) {
                lines.add("proxy=" + type.getName());
            }
        }
        return lines;
    }

    /**
     * Lists what a native image needs for a class, which the GraalVM feature of micronaut-camel-core
     * registers when the image is built.
     */
    private static void writeNativeMetadata(ClassElement element, List<String> lines, VisitorContext context) {
        if (lines.isEmpty()) {
            return;
        }
        context.visitMetaInfFile("micronaut-camel/native/" + element.getName(), element).ifPresent(file -> {
            try (Writer writer = file.openWriter()) {
                for (String line : lines) {
                    writer.write(line);
                    writer.write('\n');
                }
            } catch (IOException e) {
                throw new ProcessingException(element, "Failed to write the native image metadata: " + e.getMessage(), e);
            }
        });
    }

    @Override
    public void visitField(FieldElement element, VisitorContext context) {
        if (context.getLanguage() == VisitorContext.Language.GROOVY) {
            return;
        }
        if (element.getOwningType().isRecord()) {
            // the field of a record component is final: the parameter of the canonical constructor,
            // which @BeanInject and @PropertyInject also annotate, is the injection point
            if (isEndpointInjection(element)) {
                context.fail("@EndpointInject and @Produce are not supported on record components, which Micronaut injects with "
                    + "the constructor: inject them into a class", element);
            }
            return;
        }
        if (isEndpointInjection(element)) {
            element.annotate(INJECT);
            qualify(element, element, element.getOwningType(), context);
        } else if (element.hasDeclaredAnnotation(BEAN_INJECT)) {
            element.annotate(INJECT);
            beanInject(element, element);
        } else if (element.hasDeclaredAnnotation(PROPERTY_INJECT)) {
            propertyInject(element, element, context);
        } else if (element.hasDeclaredAnnotation(BIND_TO_REGISTRY)) {
            context.warn("@BindToRegistry on a field is not supported: declare the bean with a @Factory method", element);
        }
    }

    @Override
    public void visitMethod(MethodElement element, VisitorContext context) {
        if (context.getLanguage() == VisitorContext.Language.GROOVY) {
            return;
        }
        // before the accessor check: a @Consume method can have the name of an accessor
        if (element.hasDeclaredAnnotation(CONSUME)) {
            element.annotate(CAMEL_CONSUME);
            return;
        }
        if (element.hasDeclaredAnnotation(BIND_TO_REGISTRY)) {
            context.warn("@BindToRegistry on a method is not supported: annotate the method with @Singleton in a @Factory", element);
            return;
        }
        if (isAccessorOfAnnotatedField(element, context) || element.getOwningType().isRecord() && element.getParameters().length == 0) {
            // a Kotlin property, whose field is the injection point, or the accessor of a record component
            return;
        }
        ParameterElement[] parameters = element.getParameters();
        boolean endpoint = isEndpointInjection(element);
        boolean bean = element.hasDeclaredAnnotation(BEAN_INJECT);
        boolean property = element.hasDeclaredAnnotation(PROPERTY_INJECT);
        if ((endpoint || bean || property) && parameters.length == 1) {
            // a setter: Micronaut injects its parameter
            element.annotate(INJECT);
            if (endpoint) {
                qualify(parameters[0], element, element.getOwningType(), context);
            } else if (bean) {
                beanInject(parameters[0], element);
            } else {
                propertyInject(parameters[0], element, context);
            }
        }
        visitParameters(parameters, element.getOwningType(), context);
    }

    @Override
    public void visitConstructor(ConstructorElement element, VisitorContext context) {
        if (context.getLanguage() == VisitorContext.Language.GROOVY) {
            return;
        }
        visitParameters(element.getParameters(), element.getOwningType(), context);
    }

    /**
     * Makes a class annotated with {@code @BindToRegistry} a bean, named as the annotation names it.
     *
     * @param element The class
     */
    private static void bindToRegistry(ClassElement element) {
        String name = element.stringValue(BIND_TO_REGISTRY).orElse("");
        if (!element.hasDeclaredStereotype("jakarta.inject.Scope") && !element.hasDeclaredStereotype("io.micronaut.context.annotation.Bean")) {
            element.annotate(SINGLETON);
        }
        if (!name.isEmpty()) {
            element.annotate(NAMED, builder -> builder.value(name));
        }
    }

    /**
     * Marks a Groovy class for Camel to handle its annotations at runtime: a converter class for its converters to be
     * registered, and a class with Camel members for Camel's bean post-processor, which a converter class can also be.
     *
     * @param element The Groovy class
     * @param context The visitor context
     * @return The native image metadata of the class, as Camel reads it by reflection
     */
    private static List<String> markForCamel(ClassElement element, VisitorContext context) {
        Set<String> lines = new LinkedHashSet<>();
        if (element.hasDeclaredAnnotation(CONVERTER)) {
            if (!element.hasDeclaredStereotype("jakarta.inject.Scope")) {
                element.annotate(SINGLETON);
            }
            element.annotate(CAMEL_CONVERTERS);
            // Camel creates and invokes the converter by reflection
            lines.add(REFLECT + element.getName());
        }
        if (hasCamelMembers(element)) {
            element.annotate(CAMEL_POST_PROCESS);
            // Camel's post-processor reads the class by reflection, and proxies the interfaces of @Produce
            lines.addAll(proxies(injectedTypes(element, context)));
            lines.add(REFLECT + element.getName());
        }
        return List.copyOf(lines);
    }

    /**
     * @param element A Groovy class
     * @return Whether it has members with Camel annotations, which Camel's bean post-processor applies
     */
    private static boolean hasCamelMembers(ClassElement element) {
        Set<String> annotations = Set.of(ENDPOINT_INJECT, PRODUCE, BEAN_INJECT, PROPERTY_INJECT, CONSUME, BIND_TO_REGISTRY);
        return !element.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared()
                .annotated(metadata -> annotations.stream().anyMatch(metadata::hasDeclaredAnnotation))).isEmpty()
            || !element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()
                .annotated(metadata -> annotations.stream().anyMatch(metadata::hasDeclaredAnnotation))).isEmpty();
    }

    /**
     * @param element A class
     * @param context The visitor context
     * @return The types of its {@code @EndpointInject} and {@code @Produce} injection points, with their
     * type arguments, by {@link InjectionFactoryGenerator#typeKey(ClassElement)}
     */
    private static Map<String, ClassElement> injectedTypes(ClassElement element, VisitorContext context) {
        Map<String, ClassElement> types = new LinkedHashMap<>();
        if (!element.isRecord()) {
            for (FieldElement field : element.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared())) {
                if (isEndpointInjection(field)) {
                    addType(field.getGenericType(), types);
                }
            }
        }
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())) {
            ParameterElement[] parameters = method.getParameters();
            if (isEndpointInjection(method) && parameters.length == 1 && !method.hasDeclaredAnnotation(CONSUME)
                && !isAccessorOfAnnotatedField(method, context)) {
                addType(parameters[0].getGenericType(), types);
            }
            addParameterTypes(parameters, types);
        }
        for (ConstructorElement constructor : element.getEnclosedElements(ElementQuery.of(ConstructorElement.class))) {
            addParameterTypes(constructor.getParameters(), types);
        }
        return types;
    }

    private static void addParameterTypes(ParameterElement[] parameters, Map<String, ClassElement> types) {
        for (ParameterElement parameter : parameters) {
            if (isEndpointInjection(parameter)) {
                addType(parameter.getGenericType(), types);
            }
        }
    }

    private static void addType(ClassElement type, Map<String, ClassElement> types) {
        types.putIfAbsent(InjectionFactoryGenerator.typeKey(type), type);
    }

    /**
     * @param method  A method
     * @param context The visitor context
     * @return Whether it is the setter or getter that Kotlin generates for a property whose field carries a Camel
     * annotation, and that has the annotations of the property, if any: the field is then the injection point. An
     * accessor that Java declares, or whose annotations differ, is an injection point of its own
     */
    private static boolean isAccessorOfAnnotatedField(MethodElement method, VisitorContext context) {
        if (context.getLanguage() != VisitorContext.Language.KOTLIN) {
            return false;
        }
        String name = method.getName();
        int parameters = method.getParameters().length;
        boolean setter = name.startsWith("set") && parameters == 1;
        boolean getter = name.startsWith("get") && parameters == 0;
        if (name.length() <= 3 || !setter && !getter) {
            return false;
        }
        String property = Objects.requireNonNull(NameUtils.decapitalize(name.substring(3)));
        return method.getOwningType().getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared().named(property)).stream()
            .anyMatch(field -> (isEndpointInjection(field) || field.hasDeclaredAnnotation(BEAN_INJECT)
                || field.hasDeclaredAnnotation(PROPERTY_INJECT)) && sameCamelAnnotations(method, field));
    }

    /**
     * @return Whether every Camel injection annotation of the accessor is the one of the field
     */
    private static boolean sameCamelAnnotations(MethodElement accessor, FieldElement field) {
        for (String annotation : List.of(ENDPOINT_INJECT, PRODUCE, BEAN_INJECT, PROPERTY_INJECT)) {
            AnnotationValue<Annotation> value = accessor.getDeclaredAnnotation(annotation);
            if (value != null && !value.equals(field.getDeclaredAnnotation(annotation))) {
                return false;
            }
        }
        return true;
    }

    private void visitParameters(ParameterElement[] parameters, ClassElement owningType, VisitorContext context) {
        for (ParameterElement parameter : parameters) {
            if (isEndpointInjection(parameter)) {
                qualify(parameter, parameter, owningType, context);
            } else if (parameter.hasDeclaredAnnotation(BEAN_INJECT)) {
                beanInject(parameter, parameter);
            } else if (parameter.hasDeclaredAnnotation(PROPERTY_INJECT)) {
                propertyInject(parameter, parameter, context);
            }
        }
    }

    private static boolean isEndpointInjection(Element element) {
        return element.hasDeclaredAnnotation(ENDPOINT_INJECT) || element.hasDeclaredAnnotation(PRODUCE);
    }

    /**
     * Qualifies an injection point with {@code @CamelInject}, and copies the endpoint of the Camel
     * annotation declared on {@code source} to {@code @CamelEndpoint}.
     */
    private void qualify(TypedElement target, Element source, ClassElement owner, VisitorContext context) {
        boolean produce = source.hasDeclaredAnnotation(PRODUCE);
        String annotation = produce ? PRODUCE : ENDPOINT_INJECT;
        String uri = source.stringValue(annotation).orElse("");
        if (uri.isEmpty()) {
            context.fail("Set the endpoint URI of @" + (produce ? "Produce" : "EndpointInject")
                + ": Micronaut does not support resolving it from a property of the bean", source);
            return;
        }
        boolean binding = !produce || source.booleanValue(PRODUCE, "binding").orElse(true);
        String endpoint = uri;
        target.annotate(CAMEL_INJECT, builder -> builder.member("owner", owner.getName()));
        target.annotate(CAMEL_ENDPOINT, builder -> builder.member("uri", endpoint).member("binding", binding));
    }

    private static void beanInject(Element target, Element source) {
        String name = source.stringValue(BEAN_INJECT).orElse("");
        if (!name.isEmpty()) {
            target.annotate(NAMED, builder -> builder.value(name));
        }
    }

    private static void propertyInject(Element target, Element source, VisitorContext context) {
        String key = source.stringValue(PROPERTY_INJECT).orElse("");
        String defaultValue = source.stringValue(PROPERTY_INJECT, "defaultValue").orElse("");
        if (key.isBlank() || PLACEHOLDER_SYNTAX.matcher(key).find()) {
            context.fail("Set the property key of @PropertyInject, without the characters $ { } or :", source);
            return;
        }
        String placeholder = propertyPlaceholder(key, defaultValue);
        if (placeholder != null) {
            target.annotate(VALUE, builder -> builder.value(placeholder));
        } else {
            // a placeholder cannot hold the default value: Micronaut binds it as the default of the property
            target.annotate(PROPERTY, builder -> builder.member("name", key));
            target.annotate(BINDABLE, builder -> builder.member("defaultValue", defaultValue));
        }
    }

    /**
     * @param key          The key of {@code @PropertyInject}
     * @param defaultValue Its default value, none when empty
     * @return The Micronaut placeholder of the property, or {@code null} when the default value has
     * characters that a placeholder reads, such as a closing brace, which ends the placeholder, or
     * {@code $}, which starts a nested placeholder
     */
    static @Nullable String propertyPlaceholder(String key, String defaultValue) {
        if (defaultValue.isEmpty()) {
            return "${" + key + "}";
        }
        if (defaultValue.indexOf('$') >= 0 || defaultValue.indexOf('{') >= 0 || defaultValue.indexOf('}') >= 0) {
            return null;
        }
        // everything after the first colon is the default value
        return "${" + key + ":" + defaultValue + "}";
    }

    private static void write(ObjectDef objectDef, ClassElement originatingElement, VisitorContext context) {
        // Python compilations write Java sources, which javac compiles with the stubs of the Python classes
        VisitorContext.Language language = context.getLanguage() == VisitorContext.Language.PYTHON
            ? VisitorContext.Language.JAVA
            : context.getLanguage();
        SourceGenerator generator = SourceGenerators.findByLanguage(language).orElse(null);
        if (generator == null) {
            context.fail("No source generator for " + language + ": add micronaut-sourcegen to the annotation processor path", originatingElement);
            return;
        }
        try {
            generator.write(objectDef, context, originatingElement);
        } catch (RuntimeException e) {
            throw new ProcessingException(originatingElement, "Failed to generate " + objectDef.getName() + ": " + e.getMessage(), e);
        }
    }

}
