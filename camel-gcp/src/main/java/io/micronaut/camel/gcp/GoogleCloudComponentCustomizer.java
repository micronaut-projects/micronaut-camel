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
package io.micronaut.camel.gcp;

import io.micronaut.camel.properties.CamelComponentOptions;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.core.util.StringUtils;
import io.micronaut.gcp.GoogleCloudConfiguration;
import jakarta.inject.Singleton;
import org.apache.camel.Component;
import org.apache.camel.spi.ComponentCustomizer;
import org.apache.camel.spi.PropertyConfigurer;
import org.apache.camel.spi.PropertyConfigurerGetter;

import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Gives the Camel Google components the project and the credentials of Micronaut GCP.
 *
 * <ul>
 *     <li>The {@code projectId} of the components that have one, such as {@code google-bigquery}
 *     and {@code google-firestore}, is the project of Micronaut GCP: the {@code gcp.project-id}
 *     property, or the project that Google Cloud detects from the environment.</li>
 *     <li>The {@code serviceAccountKey} of the Google Cloud components that have one,
 *     {@code google-pubsub}, {@code google-storage}, {@code google-firestore} and
 *     {@code google-vertexai}, is the key of {@code gcp.credentials.location} or
 *     {@code gcp.credentials.encoded-key}, so they authenticate as the rest of the application
 *     rather than with the credentials that Google Cloud detects from the environment. The Google
 *     Workspace components, such as {@code google-mail}, use theirs for other accounts and are left
 *     alone.</li>
 * </ul>
 *
 * <p>A {@code camel.component.<name>.*} setting, or a value set on the component, takes
 * precedence.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Requires(classes = GoogleCloudConfiguration.class)
@Requires(property = GoogleCloud.ENABLED, notEquals = StringUtils.FALSE)
final class GoogleCloudComponentCustomizer implements ComponentCustomizer {

    private static final String PROJECT_ID = "projectId";
    private static final String SERVICE_ACCOUNT_KEY = "serviceAccountKey";
    private static final String GOOGLE_COMPONENTS = "org.apache.camel.component.google.";
    /**
     * The packages of the Google Cloud components whose service account key is a key of Google Cloud.
     */
    private static final Set<String> CLOUD_COMPONENTS = Set.of(
        GOOGLE_COMPONENTS + "firestore.",
        GOOGLE_COMPONENTS + "pubsub.",
        GOOGLE_COMPONENTS + "storage.",
        GOOGLE_COMPONENTS + "vertexai."
    );

    private final GoogleCloud googleCloud;
    private final Environment environment;

    /**
     * @param googleCloud The project and credentials of Micronaut GCP
     * @param environment The environment
     */
    GoogleCloudComponentCustomizer(GoogleCloud googleCloud, Environment environment) {
        this.googleCloud = googleCloud;
        this.environment = environment;
    }

    @Override
    public boolean isEnabled(String name, Component target) {
        return target.getClass().getName().startsWith(GOOGLE_COMPONENTS)
            && target.getComponentPropertyConfigurer() instanceof PropertyConfigurerGetter getter
            && (getter.getOptionType(PROJECT_ID, true) != null || getter.getOptionType(SERVICE_ACCOUNT_KEY, true) != null);
    }

    @Override
    public void configure(String name, Component target) {
        PropertyConfigurer configurer = target.getComponentPropertyConfigurer();
        if (configurer instanceof PropertyConfigurerGetter getter) {
            configure(name, target, configurer, getter, PROJECT_ID, googleCloud::projectId);
            String type = target.getClass().getName();
            if (CLOUD_COMPONENTS.stream().anyMatch(type::startsWith)) {
                configure(name, target, configurer, getter, SERVICE_ACCOUNT_KEY, googleCloud::serviceAccountKey);
            }
        }
    }

    private void configure(String name, Component target, PropertyConfigurer configurer, PropertyConfigurerGetter getter,
                           String option, Supplier<Optional<String>> value) {
        if (getter.getOptionType(option, true) == null || CamelComponentOptions.isSet(environment, name, option)
            || getter.getOptionValue(target, option, true) != null) {
            return;
        }
        value.get().ifPresent(v -> configurer.configure(target.getCamelContext(), target, option, v, true));
    }
}
