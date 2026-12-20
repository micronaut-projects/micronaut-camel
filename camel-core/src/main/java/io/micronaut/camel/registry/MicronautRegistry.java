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
package io.micronaut.camel.registry;

import io.micronaut.core.annotation.Internal;
import org.apache.camel.spi.BeanRepository;
import org.apache.camel.support.DefaultRegistry;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The Camel registry of a Micronaut application.
 *
 * <p>Beans come from the Micronaut bean context first, then from beans Camel binds itself, such as
 * those declared in YAML routes. When Camel expects exactly one bean of a type, for example to
 * autowire a component option, and several Micronaut beans match, the {@code @Primary} bean is used.
 * Only the selected Micronaut bean is created.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class MicronautRegistry extends DefaultRegistry {

    private final MicronautBeanRepository micronautBeans;

    /**
     * @param micronautBeans The repository of Micronaut beans
     */
    public MicronautRegistry(MicronautBeanRepository micronautBeans) {
        super(micronautBeans);
        this.micronautBeans = micronautBeans;
    }

    @Override
    public <T> @Nullable T findSingleByType(Class<T> type) {
        Set<T> camelBeans = findCamelBeansByType(type);
        if (camelBeans.isEmpty()) {
            // the Micronaut bean context selects the bean from the bean definitions
            return micronautBeans.findSingleByType(type);
        }
        if (camelBeans.size() != 1) {
            return null;
        }
        T camelBean = camelBeans.iterator().next();
        if (!micronautBeans.hasBeansOfType(type)) {
            return camelBean;
        }
        // a single bean only if Camel bound the bean Micronaut selects, for example under an alias
        T selected = micronautBeans.findSingleByType(type);
        return selected == camelBean ? selected : null;
    }

    /**
     * The beans of a type that do not come from the Micronaut bean context.
     *
     * @param type The bean type
     * @param <T>  The bean type
     * @return The beans
     */
    private <T> Set<T> findCamelBeansByType(Class<T> type) {
        Set<T> found = new LinkedHashSet<>();
        BeanRepository local = getLocalBeanRepository();
        if (local != null) {
            addAll(found, local.findByType(type));
        }
        for (BeanRepository repository : getRepositories()) {
            if (repository != micronautBeans) {
                addAll(found, repository.findByType(type));
            }
        }
        addAll(found, getSupplierRegistry().findByType(type));
        addAll(found, getFallbackRegistry().findByType(type));
        return found;
    }

    private static <T> void addAll(Set<T> found, @Nullable Collection<T> beans) {
        if (beans != null) {
            found.addAll(beans);
        }
    }
}
