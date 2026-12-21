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
package io.micronaut.camel.requires;

import io.micronaut.context.condition.Condition;
import io.micronaut.context.condition.ConditionContext;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;

/**
 * Applies camel-main's enabled switches to the Camel extensions of a {@link CamelExtension}: an
 * extension is disabled by its own switch, such as {@code camel.component.kafka.enabled=false}, or,
 * when that switch is not set, by the switch of its group, such as {@code camel.component.enabled=false}.
 * This is how camel-main decides whether it configures the extension, so its own switch set to
 * {@code true} wins over the switch of its group.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class CamelExtensionCondition implements Condition {

    private static final String ENABLED = ".enabled";

    @Override
    public boolean matches(ConditionContext context) {
        for (AnnotationValue<CamelExtension> extension : context.getComponent().getAnnotationMetadata().getAnnotationValuesByType(CamelExtension.class)) {
            String group = extension.stringValue("group").orElse(null);
            String name = extension.stringValue("name").orElse(null);
            if (group != null && name != null && !isEnabled(context, group, name)) {
                context.fail("The Camel extension " + group + "." + name + " is disabled");
                return false;
            }
        }
        return true;
    }

    private static boolean isEnabled(ConditionContext<?> context, String group, String name) {
        return context.getProperty(group + "." + name + ENABLED, Boolean.class)
            .orElseGet(() -> context.getProperty(group + ENABLED, Boolean.class).orElse(true));
    }
}
