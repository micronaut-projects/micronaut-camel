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

import io.micronaut.context.BeanContext;
import io.micronaut.context.Qualifier;
import io.micronaut.context.exceptions.NonUniqueBeanException;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanType;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.apache.camel.CamelContext;
import org.apache.camel.spi.BeanRepository;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * A Camel {@link BeanRepository} that looks beans up in the Micronaut {@link BeanContext}.
 *
 * <p>A bean is found by name when the name it is qualified with matches, such as its {@code @Named}
 * value or the configuration name of an {@code @EachProperty} bean, or, for a bean without one,
 * when its simple class name matches ignoring case, so {@code myBean} finds a bean of type
 * {@code MyBean}. Lookups by type that expect a single bean honour {@code @Primary}.</p>
 *
 * <p>The {@link CamelContext} and the beans that bootstrap it are never returned, so that Camel can
 * look up beans while the context is being created. Beans may be adapted for Camel by a
 * {@link CamelBeanAdapter}.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class MicronautBeanRepository implements BeanRepository {

    private final BeanContext beanContext;
    private final AtomicReference<@Nullable List<CamelBeanAdapter>> adapters = new AtomicReference<>();

    /**
     * @param beanContext The bean context
     */
    public MicronautBeanRepository(BeanContext beanContext) {
        this.beanContext = beanContext;
    }

    @Override
    public @Nullable Object lookupByName(String name) {
        return definitionByName(name)
            .or(() -> definitionByCollisionName(name))
            .map(this::getBean)
            .orElse(null);
    }

    @Override
    public <T> @Nullable T lookupByNameAndType(String name, Class<T> type) {
        Optional<BeanDefinition<T>> definition = select(candidates(type, name), name);
        if (definition.isPresent()) {
            return getBean(definition.get(), type);
        }
        return definitionByCollisionName(name)
            .filter(d -> type.isAssignableFrom(d.getBeanType()))
            .map(d -> getBean(d, type))
            .orElse(null);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Every bean of the type is returned, even when several beans have the same name, such as two
     * beans of the same type produced by unnamed {@code @Factory} methods. Such a name is kept by the
     * bean {@link #lookupByNameAndType(String, Class)} returns for it, if any, and the other beans
     * get the name followed by {@code #} and a number. Both lookups by name find a bean by that name
     * too.</p>
     */
    @Override
    public <T> Map<String, T> findByTypeWithName(Class<T> type) {
        Map<String, List<BeanDefinition<T>>> byName = new LinkedHashMap<>();
        for (BeanDefinition<T> definition : definitions(type)) {
            byName.computeIfAbsent(nameOf(definition), n -> new ArrayList<>(1)).add(definition);
        }
        Map<String, T> beans = new LinkedHashMap<>();
        for (Map.Entry<String, List<BeanDefinition<T>>> entry : byName.entrySet()) {
            String name = entry.getKey();
            List<BeanDefinition<T>> sameName = entry.getValue();
            if (sameName.size() == 1) {
                beans.put(name, getBean(sameName.get(0), type));
                continue;
            }
            // as for a lookup by name, an explicit qualifier wins over a match on the class name
            Optional<BeanDefinition<T>> owner = select(sameName, name);
            Map<BeanDefinition<?>, String> collisionNames = collisionNames(name);
            for (BeanDefinition<T> definition : sameName) {
                boolean keepsName = owner.filter(selected -> selected == definition).isPresent();
                beans.put(keepsName ? name : collisionNames.getOrDefault(definition, name), getBean(definition, type));
            }
        }
        return beans;
    }

    @Override
    public <T> Set<T> findByType(Class<T> type) {
        Set<T> beans = new LinkedHashSet<>();
        for (BeanDefinition<T> definition : definitions(type)) {
            beans.add(getBean(definition, type));
        }
        return beans;
    }

    @Override
    public <T> @Nullable T findSingleByType(Class<T> type) {
        try {
            // the bean context selects among the visible bean definitions, so only the selected bean is created
            return beanContext.findBean(type, VisibleQualifier.instance()).map(bean -> adapt(bean, type)).orElse(null);
        } catch (NonUniqueBeanException e) {
            return null;
        }
    }

    /**
     * Whether there is a bean of a type, without creating it.
     *
     * @param type The bean type
     * @return True if there is at least one bean of the type
     */
    boolean hasBeansOfType(Class<?> type) {
        return !definitions(type).isEmpty();
    }

    /**
     * The name Camel sees for a bean: the name it is qualified with, such as its {@code @Named} value
     * or the configuration name of an {@code @EachProperty} bean, or else its simple class name with
     * the first letter in lower case.
     *
     * @param definition The bean definition
     * @return The name
     */
    static String nameOf(BeanDefinition<?> definition) {
        return qualifiedName(definition)
            .orElseGet(() -> NameUtils.decapitalize(definition.getBeanType().getSimpleName()));
    }

    /**
     * The name a bean is qualified with: the name resolved at runtime, as for the beans of
     * {@code @EachProperty} and {@code @EachBean}, or its {@code @Named} value.
     *
     * @param definition The bean definition
     * @return The name, if the bean has one
     */
    private static Optional<String> qualifiedName(BeanDefinition<?> definition) {
        return definition.getBeanName()
            .or(() -> definition.getAnnotationMetadata().stringValue(AnnotationUtil.NAMED));
    }

    private Optional<BeanDefinition<?>> definitionByName(String name) {
        // not cached here: the bean context caches the candidates, and drops them when a bean is registered
        return select(candidates(Object.class, name), name).map(d -> d);
    }

    /**
     * The bean a lookup by name selects among candidates: the only one, or else the only one whose
     * qualifier is the name, as an explicit {@code @Named} qualifier wins over a match on the class
     * name, or else the only one whose name is exactly the name, or else the only one without a
     * qualifier whose name is the name ignoring case. Micronaut's name qualifier also
     * matches a class name that is the name followed by the type looked up, so {@code fast} matches
     * both {@code Fast} and {@code FastCodec} for the type {@code Codec}, and the bean that
     * {@link #findByTypeWithName(Class)} names {@code fast} wins.
     *
     * @param candidates The candidates
     * @param name The name
     * @param <T> The bean type
     * @return The bean, if one is selected
     */
    private static <T> Optional<BeanDefinition<T>> select(Collection<BeanDefinition<T>> candidates, String name) {
        if (candidates.size() == 1) {
            return Optional.of(candidates.iterator().next());
        }
        List<BeanDefinition<T>> named = candidates.stream()
            .filter(d -> qualifiedName(d).filter(name::equals).isPresent())
            .toList();
        if (named.size() == 1) {
            return Optional.of(named.get(0));
        }
        if (named.isEmpty()) {
            List<BeanDefinition<T>> exact = candidates.stream()
                .filter(d -> nameOf(d).equals(name))
                .toList();
            if (exact.size() == 1) {
                return Optional.of(exact.get(0));
            }
            if (exact.isEmpty()) {
                // a bean without a qualifier is found by its class name ignoring case, so Fast finds Fast
                List<BeanDefinition<T>> ignoringCase = candidates.stream()
                    .filter(d -> qualifiedName(d).isEmpty() && nameOf(d).equalsIgnoreCase(name))
                    .toList();
                if (ignoringCase.size() == 1) {
                    return Optional.of(ignoringCase.get(0));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * The bean of a name that {@link #findByTypeWithName(Class)} gives a bean that shares its name
     * with others, such as {@code reporter#1}.
     *
     * @param name The name
     * @return The bean, if the name is such a name
     */
    private Optional<BeanDefinition<?>> definitionByCollisionName(String name) {
        int separator = name.lastIndexOf('#');
        if (separator <= 0 || separator == name.length() - 1 || !isDigits(name, separator + 1)) {
            return Optional.empty();
        }
        return collisionNames(name.substring(0, separator)).entrySet().stream()
            .filter(entry -> entry.getValue().equals(name))
            .<BeanDefinition<?>>map(Map.Entry::getKey)
            .findFirst();
    }

    /**
     * The names of the beans that share a name, other than the bean a lookup by that name selects:
     * the name followed by {@code #} and a number, skipping the names of other beans. The names do
     * not depend on the type looked up, so that a lookup by name finds the bean that
     * {@link #findByTypeWithName(Class)} gives the name.
     *
     * @param name The shared name
     * @return The name of each bean
     */
    private Map<BeanDefinition<?>, String> collisionNames(String name) {
        List<BeanDefinition<Object>> sameName = candidates(Object.class, name).stream()
            .filter(d -> nameOf(d).equals(name))
            .toList();
        @Nullable BeanDefinition<Object> owner = select(sameName, name).orElse(null);
        Map<BeanDefinition<?>, String> names = new LinkedHashMap<>();
        int index = 1;
        for (BeanDefinition<Object> definition : sameName) {
            if (definition != owner) {
                String unique;
                do {
                    unique = name + '#' + index++;
                } while (!candidates(Object.class, unique).isEmpty());
                names.put(definition, unique);
            }
        }
        return names;
    }

    private static boolean isDigits(String text, int start) {
        for (int i = start; i < text.length(); i++) {
            if (!Character.isDigit(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private <T> Collection<BeanDefinition<T>> candidates(Class<T> type, String name) {
        return beanContext.getBeanDefinitions(type, Qualifiers.byName(name)).stream()
            .filter(MicronautBeanRepository::isVisible)
            .toList();
    }

    private <T> Collection<BeanDefinition<T>> definitions(Class<T> type) {
        return beanContext.getBeanDefinitions(type, VisibleQualifier.instance());
    }

    private Object getBean(BeanDefinition<?> definition) {
        return getBean(definition, Object.class);
    }

    private <T> T getBean(BeanDefinition<?> definition, Class<T> type) {
        return adapt(beanContext.getBean(definition), type);
    }

    @SuppressWarnings("unchecked")
    private <T> T adapt(Object bean, Class<T> type) {
        List<CamelBeanAdapter> beanAdapters = adapters.get();
        if (beanAdapters == null) {
            beanAdapters = List.copyOf(beanContext.getBeansOfType(CamelBeanAdapter.class));
            adapters.set(beanAdapters);
        }
        Object result = bean;
        for (CamelBeanAdapter adapter : beanAdapters) {
            Object adapted = adapter.adapt(result);
            if (type.isInstance(adapted)) {
                result = adapted;
            }
        }
        return (T) result;
    }

    private static boolean isVisible(BeanType<?> definition) {
        Class<?> beanType = definition.getBeanType();
        return !CamelContext.class.isAssignableFrom(beanType)
            && !definition.getAnnotationMetadata().hasStereotype(CamelInternal.class);
    }

    /**
     * Qualifies the beans Camel may see: neither the {@link CamelContext} nor the beans that
     * bootstrap it.
     *
     * @param <T> The bean type
     */
    private static final class VisibleQualifier<T> implements Qualifier<T> {

        private static final VisibleQualifier<?> INSTANCE = new VisibleQualifier<>();

        @SuppressWarnings("unchecked")
        static <T> Qualifier<T> instance() {
            return (Qualifier<T>) INSTANCE;
        }

        @Override
        public <B extends BeanType<T>> Stream<B> reduce(Class<T> beanType, Stream<B> candidates) {
            return candidates.filter(MicronautBeanRepository::isVisible);
        }

        @Override
        public String toString() {
            return "VisibleToCamel";
        }
    }
}
