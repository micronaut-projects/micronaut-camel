package io.micronaut.build.camel

import com.sun.source.tree.AnnotationTree
import com.sun.source.tree.AssignmentTree
import com.sun.source.tree.ClassTree
import com.sun.source.tree.CompilationUnitTree
import com.sun.source.tree.ExpressionTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.NewArrayTree
import com.sun.source.util.JavacTask
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaCompiler
import javax.tools.JavaFileObject
import javax.tools.StandardJavaFileManager
import javax.tools.ToolProvider
import java.nio.charset.StandardCharsets

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

class GenerateCamelExtensionSourcesTest {

    private static final String BACKSLASH = "\\"
    private static final String ESCAPE = BACKSLASH + "u"

    // comment ends, written plainly and as a Unicode escape, which javac translates before it reads comments
    private static final String HOSTILE_TITLE = "Evil */ class Injected {} /* " + ESCAPE + "002a/ " + BACKSLASH + ESCAPE + "002a/ @deprecated <b>&{@link X}"
    private static final List<String> HOSTILE_NAMES = ["evil", "quote\"" + ESCAPE + "0022", "back" + BACKSLASH + "slash"]

    @TempDir
    File projectDir

    @Test
    void escapesCatalogTextInTheGeneratedSources() {
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        GenerateCamelExtensionSources task = project.tasks.register('generate', GenerateCamelExtensionSources) {
            it.artifactId.set('camel-evil')
            it.packageName.set('io.micronaut.camel.components.evil')
            it.title.set(HOSTILE_TITLE)
            it.extensionNames.set(HOSTILE_NAMES)
            it.outputDirectory.set(new File(projectDir, 'out'))
        }.get()

        task.generate()

        File dir = new File(projectDir, 'out/io/micronaut/camel/components/evil')
        Map<String, CompilationUnitTree> units = parse(new File(dir, 'package-info.java'), new File(dir, 'CamelExtensionConfigurations.java'))

        CompilationUnitTree packageInfo = units['package-info.java']
        assertTrue(packageInfo.typeDecls.isEmpty(), 'the title must not close the Javadoc comment')
        CompilationUnitTree configurations = units['CamelExtensionConfigurations.java']
        assertEquals(['CamelExtensionConfigurations'], configurations.typeDecls.collect { (it as ClassTree).simpleName.toString() })

        AnnotationTree camelConfig = (configurations.typeDecls[0] as ClassTree).modifiers.annotations
            .find { it.annotationType.toString() == 'CamelConfig' }
        assertEquals(HOSTILE_NAMES, values(camelConfig, 'include'))
        assertEquals(['camel-evil'], values(camelConfig, 'artifacts'))

        String text = new File(dir, 'package-info.java').text
        assertFalse(text.contains(ESCAPE), 'no Unicode escape may reach the comment')
        assertFalse(text.contains('@deprecated'), 'no Javadoc tag may reach the comment')
    }

    @Test
    void escapesJavadoc() {
        assertEquals('a *&#47; &#92;u002a/ &#64;see &lt;b&gt; &amp; &#123;&#125; / *', GenerateCamelExtensionSources.javadoc('a */ ' + ESCAPE + '002a/ @see <b> & {} / *'))
        assertEquals('line one two', GenerateCamelExtensionSources.javadoc('line one\ntwo'))
    }

    @Test
    void writesStringLiterals() {
        assertEquals('"a\\"b' + BACKSLASH + ESCAPE + '0022c\\n"', GenerateCamelExtensionSources.javaString('a"b' + ESCAPE + '0022c\n'))
    }

    private static Map<String, CompilationUnitTree> parse(File... files) {
        JavaCompiler compiler = ToolProvider.systemJavaCompiler
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>()
        StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)
        JavacTask javac = (JavacTask) compiler.getTask(null, fileManager, diagnostics, ['-proc:none'], null, fileManager.getJavaFileObjects(files))
        Iterable<? extends CompilationUnitTree> units = javac.parse()
        List<Diagnostic<? extends JavaFileObject>> errors = diagnostics.diagnostics.findAll { it.kind == Diagnostic.Kind.ERROR }
        assertTrue(errors.isEmpty(), "The generated sources do not parse: ${errors}")
        units.collectEntries { CompilationUnitTree unit -> [(new File(unit.sourceFile.toUri()).name): unit] }
    }

    private static List<String> values(AnnotationTree annotation, String member) {
        ExpressionTree value = annotation.arguments.collect { it as AssignmentTree }
            .find { ((IdentifierTree) it.variable).name.toString() == member }.expression
        List<ExpressionTree> elements = value instanceof NewArrayTree ? (value as NewArrayTree).initializers : [value]
        elements.collect { (it as LiteralTree).value as String }
    }
}
