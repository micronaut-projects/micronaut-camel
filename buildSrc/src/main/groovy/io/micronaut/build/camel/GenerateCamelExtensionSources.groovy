package io.micronaut.build.camel

import groovy.transform.CompileStatic
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

import java.util.regex.Pattern

/**
 * Writes the sources of a Camel extension module: a class annotated with {@code @CamelConfig}, from
 * which the processor generates the configuration of the extensions of one Camel artifact, and the
 * {@code package-info.java} of its package.
 *
 * <p>The texts come from the Camel catalog: they are escaped for the Javadoc comments and string
 * literals they are written into.</p>
 */
@CacheableTask
@CompileStatic
abstract class GenerateCamelExtensionSources extends DefaultTask {

    private static final Pattern ARTIFACT_ID = ~/[A-Za-z0-9_.-]+/
    private static final Pattern PACKAGE_NAME = ~/[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*/

    @Input
    abstract Property<String> getArtifactId()

    @Input
    abstract Property<String> getPackageName()

    @Input
    abstract Property<String> getTitle()

    /**
     * The names of the components, data formats and languages of the artifact, which the processor
     * generates the configuration of: it reads their models only, not the whole catalog.
     *
     * @return The extension names
     */
    @Input
    abstract ListProperty<String> getExtensionNames()

    @OutputDirectory
    abstract DirectoryProperty getOutputDirectory()

    @TaskAction
    void generate() {
        String packageName = this.packageName.get()
        if (!PACKAGE_NAME.matcher(packageName).matches()) {
            throw new GradleException("Invalid package name: $packageName")
        }
        String artifactId = this.artifactId.get()
        if (!ARTIFACT_ID.matcher(artifactId).matches()) {
            throw new GradleException("Invalid Maven artifact ID: $artifactId")
        }
        List<String> names = extensionNames.get()
        if (names.isEmpty()) {
            throw new GradleException("No Camel extensions for $artifactId")
        }
        File dir = new File(outputDirectory.get().asFile, packageName.replace('.', '/'))
        outputDirectory.get().asFile.deleteDir()
        dir.mkdirs()
        String header = """/*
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
"""
        new File(dir, 'package-info.java').text = header + """/**
 * The configuration of Camel ${javadoc(title.get())}, generated from the Camel catalog. Camel applies these options; the
 * classes document them.
 *
 * @since 1.0.0
 */
@NullMarked
package ${packageName};

import org.jspecify.annotations.NullMarked;
"""
        String include = names.collect { String name -> javaString(name) }.join(', ')
        new File(dir, 'CamelExtensionConfigurations.java').text = header + """package ${packageName};

import io.micronaut.camel.annotation.CamelConfig;
import io.micronaut.core.annotation.Internal;

/**
 * Generates {@code @ConfigurationProperties} in this package for the components, data formats and
 * languages of <code>${javadoc(artifactId)}</code>.
 *
 * @since 1.0.0
 */
@Internal
@CamelConfig(
    configurations = {CamelConfig.Kind.COMPONENT, CamelConfig.Kind.DATAFORMAT, CamelConfig.Kind.LANGUAGE},
    include = {${include}},
    artifacts = ${javaString(artifactId)}
)
final class CamelExtensionConfigurations {

    private CamelExtensionConfigurations() {
    }
}
"""
    }

    /**
     * Escapes text for a Javadoc comment: as HTML, without comment ends, tags or Unicode escapes,
     * which the compiler translates before it reads the comment.
     *
     * @param text The text
     * @return The escaped text, on one line
     */
    static String javadoc(String text) {
        StringBuilder escaped = new StringBuilder(text.length())
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i)
            switch (c) {
                case '&': escaped.append('&amp;'); break
                case '<': escaped.append('&lt;'); break
                case '>': escaped.append('&gt;'); break
                case '@': escaped.append('&#64;'); break
                case '\\': escaped.append('&#92;'); break
                case '{': escaped.append('&#123;'); break
                case '}': escaped.append('&#125;'); break
                case '/':
                    // "*/" ends the comment
                    escaped.append(i > 0 && text.charAt(i - 1) == ('*' as char) ? '&#47;' : '/')
                    break
                default:
                    escaped.append(Character.isISOControl(c) ? ' ' as char : c)
            }
        }
        escaped.toString()
    }

    /**
     * Writes text as a Java string literal.
     *
     * @param text The text
     * @return The quoted and escaped literal
     */
    static String javaString(String text) {
        StringBuilder literal = new StringBuilder(text.length() + 2).append('"')
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i)
            switch (c) {
                case '"': literal.append('\\"'); break
                // doubled, a backslash cannot start a Unicode escape
                case '\\': literal.append('\\\\'); break
                case '\n': literal.append('\\n'); break
                case '\r': literal.append('\\r'); break
                case '\t': literal.append('\\t'); break
                default:
                    if (c < (' ' as char) || c == ('\u007f' as char)) {
                        literal.append(String.format('\\u%04x', (int) c))
                    } else {
                        literal.append(c)
                    }
            }
        }
        literal.append('"').toString()
    }
}
