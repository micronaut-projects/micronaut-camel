package io.micronaut.build.camel

import groovy.transform.CompileStatic
import org.gradle.api.Action
import org.gradle.api.Task
import org.gradle.api.tasks.javadoc.Javadoc
import org.gradle.external.javadoc.CoreJavadocOptions

/**
 * Leaves the fonts out of the output of a {@link Javadoc} task, when its javadoc tool is JDK 23 or
 * later, whose {@code --no-fonts} option does that. A task action, so the javadoc tool is resolved
 * when the task runs, not when it is configured.
 */
@CompileStatic
final class JavadocWithoutFonts implements Action<Task> {

    @Override
    void execute(Task task) {
        Javadoc javadoc = (Javadoc) task
        if (javadoc.javadocTool.get().metadata.languageVersion.asInt() >= 23) {
            ((CoreJavadocOptions) javadoc.options).addBooleanOption('-no-fonts', true)
        }
    }
}
