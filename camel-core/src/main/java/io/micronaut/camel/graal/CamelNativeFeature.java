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
package io.micronaut.camel.graal;

import io.micronaut.core.annotation.Internal;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;
import org.graalvm.nativeimage.hosted.RuntimeProxyCreation;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Registers what Camel needs at runtime in a native image, when the image is built:
 *
 * <ul>
 *     <li>the classes that Camel's service files under {@code META-INF/services/org/apache/camel} name:
 *     components, data formats, languages, configurers, URI factories, route loaders and the others
 *     Camel resolves by name and instantiates by reflection</li>
 *     <li>the type converter loaders and the fallback type converters that Camel's {@code TypeConverterLoader},
 *     {@code UberTypeConverterLoader} and {@code FallbackTypeConverter} files list</li>
 *     <li>the {@code @Produce} interfaces Camel creates proxies of, and the classes Camel invokes by
 *     reflection, which the Micronaut Camel annotation processor lists under
 *     {@code META-INF/micronaut-camel/native}</li>
 *     <li>the route builders, whose fields and methods Camel inspects, and the exception types that
 *     {@code onException} and {@code doCatch} refer to by name</li>
 *     <li>when the YAML DSL is present, the UTF-32 charsets its parser detects, rather than every charset</li>
 * </ul>
 *
 * <p>The classes Camel only instantiates, the type converter loaders, the fallback type converters, the
 * configurers and the URI factories, are registered for their constructors only. The service files are read
 * from the class path and the module path of the image.</p>
 *
 * <p>Everything else is initialized at runtime, as on the JVM.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class CamelNativeFeature implements Feature {

    static final String SERVICES = "META-INF/services/org/apache/camel/";
    static final String NATIVE_METADATA = "META-INF/micronaut-camel/native/";
    // the files that list class names, one per line, rather than a class= property
    private static final Set<String> CLASS_LISTS = Set.of(
        SERVICES + "TypeConverterLoader",
        SERVICES + "UberTypeConverterLoader",
        SERVICES + "FallbackTypeConverter"
    );
    // the service directories of the classes that Camel only instantiates
    private static final List<String> INSTANTIATED_SERVICES = List.of(SERVICES + "configurer/", SERVICES + "urifactory/");
    // snakeyaml-engine's reader, whose static initializer looks up the UTF-32 charsets it detects
    private static final String YAML_UNICODE_READER = "org.snakeyaml.engine.v2.api.YamlUnicodeReader";

    @Override
    public String getDescription() {
        return "Registers the Camel extensions and the classes Camel uses by reflection";
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        if (access.findClassByName(YAML_UNICODE_READER) != null) {
            // initialized when the image is built, the reader keeps the UTF-32 charsets in the image heap,
            // so the image does not need all charsets (-H:+AddAllCharsets)
            RuntimeClassInitialization.initializeAtBuildTime(YAML_UNICODE_READER);
        }
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        Registrar registrar = new RuntimeReflectionRegistrar();
        register(scanAll(applicationEntries(access)), access::findClassByName, registrar);
        Class<?> routesBuilder = access.findClassByName("org.apache.camel.RoutesBuilder");
        if (routesBuilder != null) {
            access.registerSubtypeReachabilityHandler((duringAnalysis, type) -> registerAll(type, registrar), routesBuilder);
        }
        access.registerSubtypeReachabilityHandler((duringAnalysis, type) -> registerType(type, registrar), Throwable.class);
    }

    /**
     * Reads the Camel service files and the native metadata files of the entries of the application.
     *
     * @param entries The directories and JAR files of the class path and module path
     * @return What they name
     */
    static Registrations scanAll(Collection<Path> entries) {
        Registrations registrations = new Registrations();
        for (Path entry : entries) {
            try {
                scan(entry, registrations);
            } catch (IOException e) {
                throw new IllegalStateException("Failed to scan " + entry + " for Camel services", e);
            }
        }
        return registrations;
    }

    /**
     * Registers the classes that the service files and the native metadata files name: all the members of the
     * reflective classes, the constructors of the classes Camel only instantiates, and the proxies of the
     * interfaces.
     *
     * @param registrations What the files name
     * @param classes       Finds a class of the image by its name, or {@code null} if it is not on its class path
     * @param registrar     The registrar
     */
    static void register(Registrations registrations, Function<String, @Nullable Class<?>> classes, Registrar registrar) {
        for (String className : registrations.reflective) {
            registerAll(classes.apply(className), registrar);
        }
        for (String className : registrations.instantiated) {
            if (!registrations.reflective.contains(className)) {
                registerConstructors(classes.apply(className), registrar);
            }
        }
        for (String className : registrations.proxies) {
            Class<?> type = classes.apply(className);
            if (type != null && type.isInterface()) {
                registrar.registerProxy(type);
            }
        }
    }

    /**
     * @param access The access of the feature
     * @return The entries of the class path and of the module path of the application, without duplicates
     */
    static Collection<Path> applicationEntries(FeatureAccess access) {
        Set<Path> entries = new LinkedHashSet<>(access.getApplicationClassPath());
        entries.addAll(access.getApplicationModulePath());
        return entries;
    }

    /**
     * Reads the Camel service files and the native metadata files of a class path or module path entry.
     *
     * @param entry         A directory or a JAR file
     * @param registrations The registrations to add to
     * @throws IOException if the entry cannot be read
     */
    static void scan(Path entry, Registrations registrations) throws IOException {
        if (Files.isDirectory(entry)) {
            scanDirectory(entry, registrations);
        } else if (Files.isRegularFile(entry) && entry.toString().endsWith(".jar")) {
            scanJar(entry, registrations);
        }
    }

    private static void scanDirectory(Path root, Registrations registrations) throws IOException {
        for (String prefix : List.of(SERVICES, NATIVE_METADATA)) {
            Path directory = root.resolve(prefix);
            if (!Files.isDirectory(directory)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(directory)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    String name = root.relativize(file).toString().replace('\\', '/');
                    try (InputStream in = Files.newInputStream(file)) {
                        read(name, in, registrations);
                    }
                }
            }
        }
    }

    private static void scanJar(Path jar, Registrations registrations) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            if (!mayContainMetadata(zip)) {
                return;
            }
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!entry.isDirectory() && (name.startsWith(SERVICES) || name.startsWith(NATIVE_METADATA))) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        read(name, in, registrations);
                    }
                }
            }
        }
    }

    /**
     * Whether a JAR contains Camel service files or native metadata files, so that the entries of the JARs
     * that do not, most of the class path, are not read. A JAR that records the directories of these files,
     * as Maven and Gradle build them, is found by those directories. A JAR need not record its directories,
     * or may record only some, such as {@code META-INF/}, so otherwise the names of its entries are searched.
     *
     * @param zip The JAR
     * @return Whether its entries need to be read
     */
    static boolean mayContainMetadata(ZipFile zip) {
        if (zip.getEntry(SERVICES) != null || zip.getEntry(NATIVE_METADATA) != null) {
            return true;
        }
        return zip.stream().map(ZipEntry::getName).anyMatch(name -> name.startsWith(SERVICES) || name.startsWith(NATIVE_METADATA));
    }

    /**
     * Reads the class names of a Camel service file or of a native metadata file.
     *
     * @param name          The path of the file
     * @param in            Its content
     * @param registrations The registrations to add to
     * @throws IOException if the file cannot be read
     */
    static void read(String name, InputStream in, Registrations registrations) throws IOException {
        if (CLASS_LISTS.contains(name)) {
            // instantiated with their no-argument constructor, and then used through their interfaces
            registrations.instantiated.addAll(lines(in));
        } else if (name.startsWith(NATIVE_METADATA)) {
            for (String line : lines(in)) {
                value(line, "reflect", registrations.reflective);
                value(line, "proxy", registrations.proxies);
            }
        } else {
            Properties properties = new Properties();
            try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            String className = properties.getProperty("class");
            if (className != null && !className.isBlank()) {
                boolean instantiated = INSTANTIATED_SERVICES.stream().anyMatch(name::startsWith);
                (instantiated ? registrations.instantiated : registrations.reflective).add(className.trim());
            }
        }
    }

    private static void value(String line, String key, Set<String> values) {
        int separator = line.indexOf('=');
        if (separator > 0 && line.substring(0, separator).trim().equals(key)) {
            String value = line.substring(separator + 1).trim();
            if (!value.isEmpty()) {
                values.add(value);
            }
        }
    }

    private static List<String> lines(InputStream in) throws IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    lines.add(trimmed);
                }
            }
        }
        return lines;
    }

    private static void registerType(Class<?> type, Registrar registrar) {
        isolated(() -> {
            registrar.register(type);
            return null;
        });
    }

    /**
     * Registers a class and its constructors, for the classes Camel only instantiates.
     *
     * @param type      The class, if it is on the class path of the image
     * @param registrar The registrar
     */
    static void registerConstructors(@Nullable Class<?> type, Registrar registrar) {
        if (type == null) {
            return;
        }
        registerType(type, registrar);
        registerMembers(type::getDeclaredConstructors, registrar);
    }

    /**
     * Registers a class and all its constructors, methods and fields. Each kind of member and each member is
     * registered on its own, so that a member whose signature refers to a class of an optional dependency
     * that is not on the class path does not prevent the registration of the others.
     *
     * @param type      The class, if it is on the class path of the image
     * @param registrar The registrar
     */
    static void registerAll(@Nullable Class<?> type, Registrar registrar) {
        if (type == null) {
            return;
        }
        registerType(type, registrar);
        registerMembers(type::getDeclaredConstructors, registrar);
        registerMembers(type::getDeclaredMethods, registrar);
        if (!registerMembers(type::getMethods, registrar)) {
            // a public method of the class refers to a missing class, so the JVM cannot list its public
            // methods, nor look one up: the public methods it inherits can still be reached, one ancestor at a time
            registerInheritedPublicMethods(type, registrar);
        }
        Field[] fields = isolated(type::getDeclaredFields);
        if (fields != null) {
            for (Field field : fields) {
                isolated(() -> {
                    registrar.register(field);
                    return null;
                });
            }
        }
    }

    /**
     * @return Whether the members could be listed
     */
    private static boolean registerMembers(Supplier<? extends Executable[]> members, Registrar registrar) {
        Executable[] executables = isolated(members);
        if (executables == null) {
            return false;
        }
        for (Executable executable : executables) {
            isolated(() -> {
                registrar.register(executable);
                return null;
            });
        }
        return true;
    }

    /**
     * Registers the public methods that the superclasses and interfaces of a class declare, each type on its
     * own, so that a type whose methods cannot be listed does not prevent the registration of the others.
     */
    private static void registerInheritedPublicMethods(Class<?> type, Registrar registrar) {
        for (Class<?> ancestor : ancestors(type)) {
            Executable[] methods = isolated(ancestor::getDeclaredMethods);
            if (methods != null) {
                registerPublic(methods, registrar);
            }
        }
    }

    /**
     * @return The superclasses and interfaces of a class, but those that cannot be listed
     */
    private static Set<Class<?>> ancestors(Class<?> type) {
        Set<Class<?>> ancestors = new LinkedHashSet<>();
        Deque<Class<?>> pending = new ArrayDeque<>();
        pending.add(type);
        while (!pending.isEmpty()) {
            Class<?> current = pending.poll();
            Class<?> superclass = isolated(current::getSuperclass);
            if (superclass != null && ancestors.add(superclass)) {
                pending.add(superclass);
            }
            Class<?>[] interfaces = isolated(current::getInterfaces);
            if (interfaces != null) {
                for (Class<?> anInterface : interfaces) {
                    if (ancestors.add(anInterface)) {
                        pending.add(anInterface);
                    }
                }
            }
        }
        return ancestors;
    }

    private static void registerPublic(Executable[] methods, Registrar registrar) {
        for (Executable method : methods) {
            if (Modifier.isPublic(method.getModifiers())) {
                isolated(() -> {
                    registrar.register(method);
                    return null;
                });
            }
        }
    }

    private static <T> @Nullable T isolated(Supplier<T> action) {
        try {
            return action.get();
        } catch (LinkageError _) {
            // a class of an optional dependency that is not on the class path
            return null;
        }
    }

    /**
     * The classes and interfaces that the service files and the native metadata files name.
     */
    static final class Registrations {
        /**
         * The classes to register with all their members.
         */
        final Set<String> reflective = new LinkedHashSet<>();
        /**
         * The classes to register with their constructors only.
         */
        final Set<String> instantiated = new LinkedHashSet<>();
        /**
         * The interfaces to register for proxies.
         */
        final Set<String> proxies = new LinkedHashSet<>();
    }

    /**
     * Registers classes and members for reflection.
     */
    interface Registrar {

        /**
         * @param type A class to register
         */
        void register(Class<?> type);

        /**
         * @param executable A constructor or method to register
         */
        void register(Executable executable);

        /**
         * @param field A field to register
         */
        void register(Field field);

        /**
         * @param type An interface to register for proxies
         */
        void registerProxy(Class<?> type);
    }

    /**
     * Registers with {@link RuntimeReflection}, when the image is built.
     */
    private static final class RuntimeReflectionRegistrar implements Registrar {

        @Override
        public void register(Class<?> type) {
            RuntimeReflection.register(type);
        }

        @Override
        public void register(Executable executable) {
            RuntimeReflection.register(executable);
        }

        @Override
        public void register(Field field) {
            RuntimeReflection.register(field);
        }

        @Override
        public void registerProxy(Class<?> type) {
            RuntimeProxyCreation.register(type);
        }
    }
}
