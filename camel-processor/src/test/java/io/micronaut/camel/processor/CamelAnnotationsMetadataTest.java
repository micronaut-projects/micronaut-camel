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

import io.micronaut.annotation.processing.TypeElementVisitorProcessor;
import io.micronaut.annotation.processing.test.JavaParser;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.inject.FieldInjectionPoint;
import io.micronaut.inject.MethodInjectionPoint;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The annotations that {@link CamelAnnotationsVisitor} adds to the beans that use Camel's annotations, read from the
 * compiled bean definitions, and the diagnostics of the annotations that it does not support.
 */
class CamelAnnotationsMetadataTest {

    @Test
    void aClassBoundToTheRegistryIsANamedSingleton() {
        AnnotationMetadata metadata = definition("test.Orders", """
            package test;

            import org.apache.camel.BindToRegistry;

            @BindToRegistry("orders")
            public class Orders {
            }
            """).getAnnotationMetadata();

        assertTrue(metadata.hasDeclaredAnnotation(Singleton.class));
        assertEquals("orders", metadata.stringValue(Named.class).orElse(null));
    }

    @Test
    void aClassBoundToTheRegistryKeepsItsScopeAndName() {
        AnnotationMetadata metadata = definition("test.Invoices", """
            package test;

            import io.micronaut.context.annotation.Prototype;
            import org.apache.camel.BindToRegistry;

            @Prototype
            @BindToRegistry
            public class Invoices {
            }
            """).getAnnotationMetadata();

        assertTrue(metadata.hasDeclaredAnnotation(Prototype.class));
        assertFalse(metadata.hasDeclaredAnnotation(Singleton.class));
        assertFalse(metadata.hasDeclaredAnnotation(Named.class));
    }

    @Test
    void settersAreInjectedWithTheBeanOrPropertyTheyName() {
        BeanDefinition<?> definition = definition("test.Shop", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.BeanInject;
            import org.apache.camel.PropertyInject;

            @Singleton
            public class Shop {

                @BeanInject("store")
                public void setStore(Object store) {
                }

                @PropertyInject("shop.name")
                public void setName(String name) {
                }
            }
            """);

        Map<String, AnnotationMetadata> parameters = new HashMap<>();
        for (MethodInjectionPoint<?, ?> method : definition.getInjectedMethods()) {
            parameters.put(method.getName(), method.getArguments()[0].getAnnotationMetadata());
        }
        assertEquals("store", parameters.get("setStore").stringValue(Named.class).orElse(null));
        assertEquals("${shop.name}", parameters.get("setName").stringValue(Value.class).orElse(null));
    }

    @Test
    void thePropertiesOfAPythonClassAreInjected() {
        PythonVisitor visitor = new PythonVisitor();
        List<String> files = new ArrayList<>();
        try (JavaParser parser = new JavaParser() {
            @Override
            protected TypeElementVisitorProcessor getTypeElementVisitorProcessor() {
                return new TypeElementVisitorProcessor() {
                    @Override
                    protected Collection<? extends TypeElementVisitor<?, ?>> findTypeElementVisitors() {
                        return List.of(visitor);
                    }
                };
            }
        }) {
            // a Java class with the bean properties that a Python class has for its attributes
            parser.generate("test.Shop", """
                package test;

                import jakarta.inject.Singleton;
                import org.apache.camel.BeanInject;
                import org.apache.camel.Produce;
                import org.apache.camel.ProducerTemplate;
                import org.apache.camel.PropertyInject;

                @Singleton
                public class Shop {

                    @Produce("direct:orders")
                    public void setOrders(ProducerTemplate orders) {
                    }

                    @BeanInject("store")
                    public void setStore(Object store) {
                    }

                    @PropertyInject("shop.name")
                    public void setName(String name) {
                    }

                    public void setSize(int size) {
                    }
                }
                """).forEach(file -> files.add(file.getName()));
        }

        Map<String, PropertyElement> properties = visitor.properties;
        assertTrue(properties.get("orders").hasDeclaredAnnotation(Inject.class));
        assertEquals("test.Shop", properties.get("orders").stringValue(CamelAnnotationsVisitor.CAMEL_INJECT, "owner").orElse(null));
        assertEquals("direct:orders", properties.get("orders").stringValue(CamelAnnotationsVisitor.CAMEL_ENDPOINT, "uri").orElse(null));
        assertTrue(properties.get("store").hasDeclaredAnnotation(Inject.class));
        assertEquals("store", properties.get("store").stringValue(Named.class).orElse(null));
        assertEquals("${shop.name}", properties.get("name").stringValue(Value.class).orElse(null));
        assertFalse(properties.get("size").hasDeclaredAnnotation(Inject.class));
        // the factory of the endpoints is a Java source
        assertTrue(files.stream().anyMatch(file -> file.contains("SOURCE_OUTPUT/test/") && file.endsWith(".java")), files::toString);
    }

    @Test
    void aDefaultValueThatAPlaceholderCannotHoldIsTheDefaultOfTheProperty() {
        BeanDefinition<?> definition = definition("test.Greeter", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.PropertyInject;

            @Singleton
            public class Greeter {

                @PropertyInject(value = "greeting", defaultValue = "{hello}")
                String greeting;
            }
            """);

        FieldInjectionPoint<?, ?> field = definition.getInjectedFields().iterator().next();
        AnnotationMetadata metadata = field.getAnnotationMetadata();
        assertEquals("greeting", metadata.stringValue(Property.class, "name").orElse(null));
        assertEquals("{hello}", metadata.stringValue(Bindable.class, "defaultValue").orElse(null));
        assertFalse(metadata.hasDeclaredAnnotation(Value.class));
    }

    @Test
    void bindingFieldsAndMethodsToTheRegistryIsReported() {
        List<String> warnings = warnings("test.Registrations", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.BindToRegistry;

            @Singleton
            public class Registrations {

                @BindToRegistry("field")
                Object field = new Object();

                @BindToRegistry("method")
                public Object method() {
                    return new Object();
                }
            }
            """);

        assertTrue(warnings.contains("@BindToRegistry on a field is not supported: declare the bean with a @Factory method"),
            warnings::toString);
        assertTrue(warnings.contains("@BindToRegistry on a method is not supported: annotate the method with @Singleton in a @Factory"),
            warnings::toString);
    }

    @Test
    void fallbackConvertersAreReported() {
        List<String> warnings = warnings("test.FallbackConverters", """
            package test;

            import org.apache.camel.Converter;

            @Converter
            public class FallbackConverters {

                @Converter(fallback = true)
                public static Object convert(Object value) {
                    return value;
                }
            }
            """);

        assertTrue(warnings.contains("Fallback converters are not supported: register a TypeConverter with the TypeConverterRegistry"),
            warnings::toString);
    }

    @Test
    void aPrivateConverterClassIsReported() {
        assertFails("A @Converter class must not be private", "test.Outer", """
            package test;

            import org.apache.camel.Converter;

            public class Outer {

                @Converter
                private static class Hidden {

                    @Converter
                    public static Integer toInt(String value) {
                        return Integer.valueOf(value);
                    }
                }
            }
            """);
    }

    @Test
    void instanceConvertersNeedABeanOrAConstructorWithoutArguments() {
        assertFails("The @Converter class has instance converter methods", "test.RateConverters", """
            package test;

            import org.apache.camel.Converter;

            @Converter
            public class RateConverters {

                private final int rate;

                public RateConverters(int rate) {
                    this.rate = rate;
                }

                @Converter
                public Integer toInt(String value) {
                    return Integer.valueOf(value) * rate;
                }
            }
            """);
    }

    @Test
    void recordComponentsCannotInjectEndpoints() {
        assertFails("@EndpointInject and @Produce are not supported on record components", "test.Route", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Produce;
            import org.apache.camel.ProducerTemplate;

            @Singleton
            public record Route(@Produce("direct:route") ProducerTemplate template) {
            }
            """);
    }

    @Test
    void anEndpointNeedsAUri() {
        assertFails("Set the endpoint URI of @Produce", "test.Unnamed", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Produce;
            import org.apache.camel.ProducerTemplate;

            @Singleton
            public class Unnamed {

                @Produce(property = "endpoint")
                ProducerTemplate template;
            }
            """);
    }

    @Test
    void aPropertyKeyIsNotAPlaceholder() {
        assertFails("Set the property key of @PropertyInject", "test.Placeholders", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.PropertyInject;

            @Singleton
            public class Placeholders {

                @PropertyInject("${shop.name}")
                String name;
            }
            """);
    }

    @Test
    void aPrivateTypeArgumentOfAnInjectedTypeIsReported() {
        assertFails("the type is not visible to the generated factory", "test.Couriers", """
            package test;

            import jakarta.inject.Singleton;
            import org.apache.camel.Produce;

            @Singleton
            public class Couriers {

                public interface Sender<T> {
                    void send(T value);
                }

                private static class Parcel {
                }

                @Produce("direct:parcels")
                Sender<Parcel> parcels;
            }
            """);
    }

    private static void assertFails(String message, String className, String source) {
        RuntimeException error = assertThrows(RuntimeException.class, () -> definition(className, source));
        assertTrue(error.getMessage().contains(message), error::getMessage);
    }

    /**
     * @return The messages of the warnings of the compilation of the source
     */
    private static List<String> warnings(String className, String source) {
        try (JavaParser parser = new JavaParser()) {
            parser.generate(className, source);
            return parser.getDiagnosticCollector().getDiagnostics().stream()
                .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.WARNING
                    || diagnostic.getKind() == Diagnostic.Kind.MANDATORY_WARNING)
                .map(diagnostic -> diagnostic.getMessage(null))
                .toList();
        }
    }

    /**
     * Compiles the source and loads the bean definition of the class.
     */
    private static BeanDefinition<?> definition(String className, String source) {
        Map<String, byte[]> classes = new HashMap<>();
        try (JavaParser parser = new JavaParser()) {
            for (JavaFileObject file : parser.generate(className, source)) {
                String name = file.getName();
                if (name.endsWith(".class")) {
                    String path = name.substring(name.indexOf("CLASS_OUTPUT/") + "CLASS_OUTPUT/".length(), name.length() - ".class".length());
                    classes.put(path.replace('/', '.'), read(file));
                }
            }
        }
        ClassLoader loader = new ClassLoader(CamelAnnotationsMetadataTest.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] bytes = classes.get(name);
                if (bytes == null) {
                    throw new ClassNotFoundException(name);
                }
                return defineClass(name, bytes, 0, bytes.length);
            }
        };
        int dot = className.lastIndexOf('.');
        String definitionName = className.substring(0, dot + 1) + "$" + className.substring(dot + 1) + "$Definition";
        try {
            Object definition = loader.loadClass(definitionName).getDeclaredConstructor().newInstance();
            return definition instanceof BeanDefinitionReference<?> reference ? reference.load() : (BeanDefinition<?>) definition;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("No bean definition " + definitionName + " in " + classes.keySet(), e);
        }
    }

    /**
     * Visits the classes of a Java compilation as those of a Python one, whose attributes are not visited as fields.
     */
    private static final class PythonVisitor implements TypeElementVisitor<Object, Object> {

        private final Map<String, PropertyElement> properties = new HashMap<>();

        @Override
        public VisitorKind getVisitorKind() {
            return VisitorKind.ISOLATING;
        }

        @Override
        public void visitClass(ClassElement element, VisitorContext context) {
            VisitorContext python = (VisitorContext) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {VisitorContext.class},
                (proxy, method, arguments) -> method.getName().equals("getLanguage") ? VisitorContext.Language.PYTHON : method.invoke(context, arguments));
            new CamelAnnotationsVisitor().visitClass(element, python);
            element.getBeanProperties().forEach(property -> properties.put(property.getName(), property));
        }
    }

    private static byte[] read(JavaFileObject file) {
        try (InputStream input = file.openInputStream()) {
            return input.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
