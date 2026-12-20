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

import io.micronaut.context.BeanContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Finds the one bean that an integration gives a Camel component, such as the connection factory of
 * a Micronaut messaging module: the only candidate, or the primary one when there are several. When
 * there are several candidates and none is primary, there is no bean to give, and the component is
 * left for the application to configure, instead of failing with a
 * {@link io.micronaut.context.exceptions.NonUniqueBeanException}.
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
     * @param beanContext The bean context
     * @param type        The type of bean
     * @param <T>         The type of bean
     * @return The only bean of the type, or the primary one, if any
     */
    public static <T> Optional<T> findSingle(BeanContext beanContext, Class<T> type) {
        return findSingle(beanContext, type, null, definition -> true);
    }

    /**
     * @param beanContext The bean context
     * @param type        The type of bean
     * @param name        The name of the bean, or {@code null} for a bean of any name
     * @param filter      Selects the candidates among the beans of the type, by their definition
     * @param <T>         The type of bean
     * @return The only bean that matches, or the primary one, if any
     */
    public static <T> Optional<T> findSingle(BeanContext beanContext,
                                             Class<T> type,
                                             @Nullable String name,
                                             Predicate<? super BeanDefinition<T>> filter) {
        Collection<BeanDefinition<T>> definitions = name == null
            ? beanContext.getBeanDefinitions(type)
            : beanContext.getBeanDefinitions(type, Qualifiers.byName(name));
        List<BeanDefinition<T>> candidates = definitions.stream().filter(filter).toList();
        List<BeanDefinition<T>> matching = candidates.size() > 1
            ? candidates.stream().filter(BeanDefinition::isPrimary).toList()
            : candidates;
        if (matching.size() == 1) {
            return Optional.of(beanContext.getBean(matching.get(0)));
        }
        if (!candidates.isEmpty() && LOG.isDebugEnabled()) {
            LOG.debug("Not selecting a {} for Camel among {} beans, none of which is primary", type.getSimpleName(), candidates.size());
        }
        return Optional.empty();
    }
}
