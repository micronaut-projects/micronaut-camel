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
package io.micronaut.camel;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.Qualifier;
import io.micronaut.context.exceptions.NonUniqueBeanException;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;

/**
 * Finds the one bean that an integration gives a Camel component, such as the connection factory of
 * a Micronaut messaging module: the one that an injection point would get, so the only candidate, or
 * the primary one when there are several. When Micronaut cannot choose among several, there is no bean
 * to give, and the component is left for the application to configure.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class BeanProviders {

    private static final Logger LOG = LoggerFactory.getLogger(BeanProviders.class);

    private BeanProviders() {
    }

    /**
     * {@link BeanProvider#isResolvable()} is no alternative: it is {@code false} when there are several
     * beans, even if one of them is primary.
     *
     * @param provider  The provider of the beans
     * @param qualifier Selects the candidates, or {@code null} for all the beans of the provider
     * @param <T>       The type of bean
     * @return The bean, or empty when there is none or Micronaut cannot choose among several
     */
    public static <T> Optional<T> findSingle(BeanProvider<T> provider, @Nullable Qualifier<T> qualifier) {
        try {
            return provider.find(qualifier);
        } catch (NonUniqueBeanException e) {
            LOG.debug("Not selecting a bean for Camel: {}", e.getMessage());
            return Optional.empty();
        }
    }
}
