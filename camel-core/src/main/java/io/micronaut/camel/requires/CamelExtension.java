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

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Names the Camel extension a generated requirement annotation, such as {@code @RequiresCamelKafka},
 * depends on, so that {@link CamelExtensionCondition} applies camel-main's enabled switches to it.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.ANNOTATION_TYPE, ElementType.TYPE, ElementType.METHOD, ElementType.PACKAGE})
@Repeatable(CamelExtensions.class)
@Requires(condition = CamelExtensionCondition.class)
public @interface CamelExtension {

    /**
     * @return The configuration group of the extension, such as {@code camel.component}
     */
    String group();

    /**
     * @return The name of the extension, such as {@code kafka}
     */
    String name();
}
