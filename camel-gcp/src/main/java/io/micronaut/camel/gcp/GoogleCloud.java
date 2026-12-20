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

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.gcp.GoogleCloudConfiguration;
import io.micronaut.gcp.credentials.GoogleCredentialsConfiguration;
import jakarta.inject.Singleton;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * The Google Cloud project and credentials of Micronaut GCP, as the Camel Google components use them.
 *
 * <p>The project is looked up once: when it is not the {@code gcp.project-id} property, the Google
 * Cloud libraries detect it from the environment, which outside Google Cloud means waiting for the
 * metadata server of Compute Engine to not answer, and Micronaut GCP does it again on every call
 * while it finds no project.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Internal
@Requires(classes = GoogleCloudConfiguration.class)
@Requires(property = GoogleCloud.ENABLED, notEquals = StringUtils.FALSE)
final class GoogleCloud {

    /**
     * The property that disables the integration with Micronaut GCP when {@code false}.
     */
    static final String ENABLED = "micronaut.camel.gcp.enabled";

    private final Supplier<Optional<String>> projectId;
    private final Supplier<Optional<String>> serviceAccountKey;

    /**
     * @param configuration The Google Cloud configuration
     * @param credentials   The configuration of the credentials of Micronaut GCP
     */
    GoogleCloud(BeanProvider<GoogleCloudConfiguration> configuration, BeanProvider<GoogleCredentialsConfiguration> credentials) {
        this.projectId = SupplierUtil.memoized(() -> configuration.find(null)
            .filter(GoogleCloudConfiguration::hasProjectId)
            .map(GoogleCloudConfiguration::getProjectId));
        this.serviceAccountKey = SupplierUtil.memoized(() -> credentials.find(null).flatMap(GoogleCloud::serviceAccountKey));
    }

    /**
     * @return The project of the application, if it has one
     */
    Optional<String> projectId() {
        return projectId.get();
    }

    /**
     * @return The service account key of {@code gcp.credentials.*}, as a Camel resource: the
     * {@code file:} of {@code gcp.credentials.location} or the {@code base64:} of
     * {@code gcp.credentials.encoded-key}; empty when the credentials are those that Google Cloud
     * detects from the environment
     * @throws ConfigurationException if both {@code gcp.credentials.location} and {@code gcp.credentials.encoded-key} are set
     */
    Optional<String> serviceAccountKey() {
        return serviceAccountKey.get();
    }

    private static Optional<String> serviceAccountKey(GoogleCredentialsConfiguration credentials) {
        if (!credentials.isEnabled()) {
            return Optional.empty();
        }
        Optional<String> location = credentials.getLocation().filter(StringUtils::isNotEmpty);
        Optional<String> encodedKey = credentials.getEncodedKey().filter(StringUtils::isNotEmpty);
        if (location.isPresent() && encodedKey.isPresent()) {
            // rejected as Micronaut GCP rejects it, which the application may never ask for its credentials
            throw new ConfigurationException("Both gcp.credentials.location and gcp.credentials.encoded-key are set: set only one of them");
        }
        return location.map(file -> "file:" + file).or(() -> encodedKey.map(key -> "base64:" + key));
    }
}
