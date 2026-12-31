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

import io.micronaut.annotation.processing.test.JavaParser;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.generator.SourceGenerators;
import io.micronaut.sourcegen.model.ObjectDef;
import org.apache.camel.catalog.DefaultCamelCatalog;
import org.apache.camel.tooling.model.ComponentModel;
import org.apache.camel.tooling.model.MainModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CamelConfigVisitorTest {

    @Test
    void generatesRequirementAnnotations() {
        Map<String, String> sources = generate("""
            package test;

            import io.micronaut.camel.annotation.CamelConfig;

            @CamelConfig(requirements = {CamelConfig.Kind.COMPONENT, CamelConfig.Kind.DATAFORMAT}, include = {"aws2-s3", "jackson"})
            final class Marker {
            }
            """);

        String component = sources.get("RequiresCamelAws2S3.java");
        assertTrue(component.contains("public @interface RequiresCamelAws2S3"), component);
        assertTrue(component.contains("resources = \"classpath:META-INF/services/org/apache/camel/component/aws2-s3\""), component);
        assertTrue(component.contains("@CamelExtension("), component);
        assertTrue(component.contains("group = \"camel.component\""), component);
        assertTrue(component.contains("name = \"aws2-s3\""), component);

        String dataFormat = sources.get("RequiresCamelJacksonDataFormat.java");
        assertTrue(dataFormat.contains("classpath:META-INF/services/org/apache/camel/dataformat/jackson"), dataFormat);
        assertEquals(2, sources.size(), sources::toString);
    }

    @Test
    void hyphenatesThePrefixOfCamelCaseExtensions() {
        Map<String, String> sources = generate("""
            package test;

            import io.micronaut.camel.annotation.CamelConfig;

            @CamelConfig(requirements = CamelConfig.Kind.LANGUAGE, configurations = CamelConfig.Kind.LANGUAGE, include = "exchangeProperty")
            final class Marker {
            }
            """);

        String requirement = sources.get("RequiresCamelExchangePropertyLanguage.java");
        assertTrue(requirement.contains("group = \"camel.language\""), requirement);
        assertTrue(requirement.contains("name = \"exchange-property\""), requirement);
        assertTrue(requirement.contains("camel.language.exchange-property.enabled=false"), requirement);
        // the service file keeps the name of the extension
        assertTrue(requirement.contains("classpath:META-INF/services/org/apache/camel/language/exchangeProperty"), requirement);
        String configuration = sources.get("ExchangePropertyLanguageConfiguration.java");
        assertTrue(configuration.contains("@ConfigurationProperties(\"camel.language.exchange-property\")"), configuration);
    }

    @Test
    void generatesComponentConfiguration() {
        Map<String, String> sources = generate("""
            package test;

            import io.micronaut.camel.annotation.CamelConfig;

            @CamelConfig(configurations = CamelConfig.Kind.COMPONENT, include = "timer")
            final class Marker {
            }
            """);

        String configuration = sources.get("TimerComponentConfiguration.java");
        assertTrue(configuration.contains("@ConfigurationProperties(\"camel.component.timer\")"), configuration);
        assertTrue(configuration.contains("property = \"camel.component.timer\""), configuration);
        // the requirement annotation generated into micronaut-camel-core
        assertTrue(configuration.contains("@RequiresCamelTimer"), configuration);
        assertTrue(configuration.contains("public void setIncludeMetadata(Boolean includeMetadata)"), configuration);
        assertTrue(configuration.contains("public Boolean getEnabled()"), configuration);
        assertTrue(configuration.contains("defaultValue = \"true\""), configuration);
        // endpoint options are not component options
        assertFalse(configuration.contains("setPeriod"), configuration);
    }

    @Test
    void generatesOnlyTheExtensionsOfTheSelectedArtifacts() {
        // camel-avro has the avro data format, and camel-avro-rpc an avro component
        Map<String, String> sources = generate("""
            package test;

            import io.micronaut.camel.annotation.CamelConfig;

            @CamelConfig(configurations = {CamelConfig.Kind.COMPONENT, CamelConfig.Kind.DATAFORMAT}, include = "avro", artifacts = "camel-avro")
            final class Marker {
            }
            """);

        String dataFormat = sources.get("AvroDataFormatConfiguration.java");
        assertTrue(dataFormat != null && dataFormat.contains("@ConfigurationProperties(\"camel.dataformat.avro\")"), sources::toString);
        assertFalse(sources.containsKey("AvroComponentConfiguration.java"), sources::toString);
        assertEquals(1, sources.size(), sources::toString);
    }

    @Test
    void mapsOptionTypes() {
        Map<String, String> sources = generate("""
            package test;

            import io.micronaut.camel.annotation.CamelConfig;

            @CamelConfig(configurations = CamelConfig.Kind.COMPONENT, include = "kafka")
            final class Marker {
            }
            """);

        String configuration = sources.get("KafkaComponentConfiguration.java");
        assertTrue(configuration.contains("private String brokers;"), configuration);
        assertTrue(configuration.contains("private Integer maxPollRecords;"), configuration);
        assertTrue(configuration.contains("private Map<String, String> additionalProperties;"), configuration);
        // a bean of a Kafka type is referenced by name
        assertTrue(configuration.contains("private String kafkaClientFactory;"), configuration);
        assertTrue(configuration.contains("When not set, Camel uses the single bean of that type"), configuration);
    }

    @Test
    void generatesMainConfigurationGroups() {
        Map<String, String> sources = generate("""
            package test;

            import io.micronaut.camel.annotation.CamelConfig;

            @CamelConfig(main = {"camel.main", "camel.vault.*"})
            final class Marker {
            }
            """);

        String main = sources.get("CamelMainConfiguration.java");
        assertTrue(main.contains("@ConfigurationProperties(\"camel.main\")"), main);
        assertTrue(main.contains("public void setShutdownTimeout(Integer shutdownTimeout)"), main);
        // a group the metadata does not declare, kebab-cased for Micronaut
        String springConfig = sources.get("CamelVaultSpringConfigConfiguration.java");
        assertTrue(springConfig.contains("@ConfigurationProperties(\"camel.vault.spring-config\")"), springConfig);
        assertTrue(sources.containsKey("CamelVaultAwsConfiguration.java"));
        assertFalse(sources.containsKey("CamelRestConfiguration.java"));
    }

    @Test
    void generatesTheNamesOfTheMapOptions() {
        Map<String, String> sources = generate("""
            package test;

            import io.micronaut.camel.annotation.CamelConfig;

            @CamelConfig(mapOptions = true)
            final class Marker {
            }
            """);

        String options = sources.get("CamelMapOptions.java");
        assertEquals(1, sources.size(), sources::toString);
        String values = options.substring(options.indexOf(" VALUES"), options.indexOf(';', options.indexOf(" VALUES")));
        String groups = options.substring(options.indexOf(" GROUPS"), options.indexOf(';', options.indexOf(" GROUPS")));
        assertTrue(values.contains("\"camel.rest.api-properties\""), options);
        // its class is not on the classpath
        assertTrue(values.contains("\"camel.cluster.kubernetes.cluster-labels\""), options);
        assertFalse(values.contains("camel.threadpool.config"), options);
        assertTrue(groups.contains("\"camel.threadpool.config\""), options);
        assertFalse(groups.contains("camel.rest"), options);
    }

    @Test
    void groupsMainOptionsByPrefix() {
        MainModel model = new DefaultCamelCatalog(true).mainModel();
        Map<String, List<MainModel.MainOptionModel>> groups = CamelConfigVisitor.mainGroups(model);

        assertTrue(groups.containsKey("camel.main"));
        assertTrue(groups.containsKey("camel.vault.springConfig"));
        assertEquals(model.getOptions().size(), groups.values().stream().mapToInt(List::size).sum());
    }

    @Test
    void namesAreJavaIdentifiers() {
        assertEquals("Aws2S3", Names.typeName("aws2-s3"));
        assertEquals("CamelClusterJgroupsRaft", Names.typeName("camel.cluster.jgroups-raft"));
        assertEquals("camel.telemetry-dev", Names.kebabPrefix("camel.telemetryDev"));
        assertEquals("a &lt;b&gt; &#64;c $$d", Names.javadoc("a <b> @c $d"));
    }

    @Test
    void javadocTextCannotFormUnicodeEscapes() {
        // an even number of backslashes before the u keeps the escape active once one is added
        assertEquals("a &#92;&#92;u002a/ b", Names.javadoc("a \\\\u002a/ b"));
        assertEquals("a *&#47; b", Names.javadoc("a */ b"));
        assertEquals("{@code camel.component.kafka}", Names.code("camel.component.kafka"));
        assertEquals("{@code a$$b}", Names.code("a$b"));
        assertEquals("<code>a}b &#92;u002a/ *&#47;</code>", Names.code("a}b \\u002a/ */"));
    }

    @Test
    void catalogTextCannotInjectCode(@TempDir Path output) throws Exception {
        // a Unicode escape of '*' followed by '/' would end the Javadoc comment and declare the field
        String injection = "Injected \\\\u002a/ public int injected; /** ";
        ComponentModel model = new ComponentModel();
        model.setName("evil");
        model.setTitle("Evil " + injection);
        model.setDescription(injection);
        model.setGroupId("org.apache.camel");
        model.setArtifactId("camel-evil} \\\\u002a/ public int artifact; /** ");
        model.addComponentOption(option("brokers", injection, "a}b \\\\u002a/ public int value; /** "));

        Class<?> configuration = compile(output, ConfigurationGenerator.extensionConfiguration("test", CamelKind.COMPONENT, model,
            visitorContext(), type -> false));
        Class<?> requirement = compile(output, RequirementGenerator.requirement("test", CamelKind.COMPONENT, model));

        assertEquals(List.of("brokers", "enabled"), fieldNames(configuration));
        assertEquals(List.of(), fieldNames(requirement));
    }

    @Test
    void optionNamesOfTheSamePropertyGenerateItOnce(@TempDir Path output) throws Exception {
        ComponentModel model = new ComponentModel();
        model.setName("collisions");
        model.setTitle("Collisions");
        model.setGroupId("org.apache.camel");
        model.setArtifactId("camel-collisions");
        model.addComponentOption(option("class", "The class", null));
        model.addComponentOption(option("foo-bar", "Dashed", null));
        model.addComponentOption(option("fooBar", "Camel case", null));
        model.addComponentOption(option("Enabled", "Enabled option", null));

        Class<?> configuration = compile(output, ConfigurationGenerator.extensionConfiguration("test", CamelKind.COMPONENT, model,
            visitorContext(), type -> false));

        assertEquals(List.of("optionClass", "optionFooBar", "Enabled"), fieldNames(configuration));
        assertEquals(String.class, configuration.getMethod("getClassOption").getReturnType());
        configuration.getMethod("setClass", String.class);
        configuration.getMethod("setFooBar", String.class);
        assertEquals("foo-bar", ConfigurationGenerator.propertyName("fooBar"));
        assertEquals("foo-bar", ConfigurationGenerator.propertyName("foo-bar"));
    }

    private static ComponentModel.ComponentOptionModel option(String name, String description, String defaultValue) {
        ComponentModel.ComponentOptionModel option = new ComponentModel.ComponentOptionModel();
        option.setName(name);
        option.setType("string");
        option.setJavaType("java.lang.String");
        option.setDescription(description);
        option.setDefaultValue(defaultValue);
        return option;
    }

    private static List<String> fieldNames(Class<?> type) {
        return Arrays.stream(type.getDeclaredFields()).map(Field::getName).toList();
    }

    /**
     * Writes the source of a generated type and compiles it.
     */
    private static Class<?> compile(Path output, ObjectDef objectDef) throws Exception {
        StringWriter source = new StringWriter();
        SourceGenerators.findByLanguage(VisitorContext.Language.JAVA).orElseThrow().write(objectDef, source);
        Path file = output.resolve("src").resolve(objectDef.getName().replace('.', '/') + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, source.toString());
        Path classes = Files.createDirectories(output.resolve("classes"));

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
            boolean compiled = compiler.getTask(null, fileManager, diagnostics,
                List.of("-proc:none", "-d", classes.toString(), "-classpath", System.getProperty("java.class.path")),
                null, fileManager.getJavaFileObjects(file)).call();
            assertTrue(compiled, () -> diagnostics.getDiagnostics() + "\n" + source);
        }
        // a backslash that an even number of backslashes precede starts a Unicode escape
        assertFalse(Pattern.compile("(?<!\\\\)(\\\\\\\\)*\\\\u").matcher(source.toString()).find(), source::toString);
        try (URLClassLoader loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, CamelConfigVisitorTest.class.getClassLoader())) {
            return loader.loadClass(objectDef.getName());
        }
    }

    /**
     * A visitor context that finds no class, so that the generated configuration declares its requirements itself.
     */
    private static VisitorContext visitorContext() {
        return (VisitorContext) Proxy.newProxyInstance(VisitorContext.class.getClassLoader(), new Class<?>[]{VisitorContext.class},
            (proxy, method, args) -> {
                if (method.getName().equals("getClassElement")) {
                    return Optional.empty();
                }
                throw new UnsupportedOperationException(method.getName());
            });
    }

    private static Map<String, String> generate(String source) {
        try (JavaParser parser = new JavaParser()) {
            Iterable<? extends JavaFileObject> generated = parser.generate("test.Marker", source);
            return StreamSupport.stream(generated.spliterator(), false)
                .filter(file -> file.getName().endsWith(".java"))
                .collect(Collectors.toMap(
                    file -> file.getName().substring(file.getName().lastIndexOf('/') + 1),
                    CamelConfigVisitorTest::read));
        }
    }

    private static String read(JavaFileObject file) {
        try {
            return file.getCharContent(true).toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
