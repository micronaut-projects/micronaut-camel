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
package io.micronaut.camel.properties;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.value.PropertyResolver;

import java.util.List;

/**
 * Tells whether an option of a Camel component is set in the Micronaut configuration, so that the
 * integrations with Micronaut modules never override a {@code camel.component.<name>.<option>} setting, or
 * the {@code camel.beans.<name>.<option>} setting of a component declared as a bean.
 *
 * <p>Many components keep their options in a configuration object, which camel-main also configures
 * with {@code camel.component.<name>.configuration.<option>}, or replaces as a whole with
 * {@code camel.component.<name>.configuration} (a bean reference such as {@code #bean:name}). Both
 * count as setting the option. The entries of a map or {@code Properties} option, such as
 * {@code camel.component.paho-mqtt5.ssl-client-props.com.ibm.ssl.protocol}, count as setting it too.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class CamelComponentOptions {

    private static final String CONFIGURATION = "configuration";
    // the options of a component, and those of a component declared as a bean, whose name is its scheme
    private static final List<String> PREFIXES = List.of("camel.component.", "camel.beans.");

    private CamelComponentOptions() {
    }

    /**
     * @param resolver  The property resolver, usually the environment
     * @param component The name of the component, such as {@code kafka}
     * @param options   The names of the options, in camel case, such as {@code connectionFactory}
     * @return Whether any of the options is set with {@code camel.component.<component>.<option>} or
     * {@code camel.component.<component>.configuration.<option>}, or the configuration object of the
     * component is set with {@code camel.component.<component>.configuration}, or the same under
     * {@code camel.beans.<component>}
     */
    public static boolean isSet(PropertyResolver resolver, String component, String... options) {
        return PREFIXES.stream().anyMatch(prefix -> isAnySet(resolver, prefix + component + '.', options));
    }

    private static boolean isAnySet(PropertyResolver resolver, String prefix, String... options) {
        if (isConfigurationObjectSet(resolver, prefix + CONFIGURATION)) {
            return true;
        }
        for (String option : options) {
            if (isSet(resolver, prefix, option) || isSet(resolver, prefix + CONFIGURATION + '.', option)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSet(PropertyResolver resolver, String prefix, String option) {
        String hyphenated = prefix + NameUtils.hyphenate(option);
        String camelCase = prefix + option;
        // the entries of a map or Properties option, such as ssl-client-props.com.ibm.ssl.protocol in a flat
        // property source, are properties under the option rather than the option itself
        return resolver.containsProperty(hyphenated) || resolver.containsProperty(camelCase)
            || resolver.containsProperties(hyphenated) || resolver.containsProperties(camelCase);
    }

    private static boolean isConfigurationObjectSet(PropertyResolver resolver, String name) {
        // a nested configuration.<option> property also appears as a map under configuration: only a
        // value without nested options replaces the configuration object
        return resolver.containsProperty(name) && resolver.getPropertyEntries(name).isEmpty();
    }
}
