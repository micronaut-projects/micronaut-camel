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
package io.micronaut.camel.ehcache;

import io.micronaut.cache.ehcache.EhcacheSyncCache;
import io.micronaut.cache.ehcache.configuration.EhcacheConfiguration;
import io.micronaut.camel.properties.CamelComponentOptions;
import io.micronaut.camel.requires.RequiresCamelEhcache;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.context.exceptions.NonUniqueBeanException;
import io.micronaut.core.util.StringUtils;
import jakarta.inject.Singleton;
import org.apache.camel.Component;
import org.apache.camel.component.ehcache.EhcacheComponent;
import org.apache.camel.spi.ComponentCustomizer;
import org.ehcache.CacheManager;
import org.ehcache.config.CacheConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Sets the {@code cacheManager} of the Camel Ehcache component to the {@link CacheManager} of
 * Micronaut Cache for Ehcache, unless the component has a cache manager, a cache manager
 * configuration or a cache configuration URI of its own. The caches of {@code ehcache.caches.*} are
 * then shared by the routes and the Micronaut cache annotations, with the key and value types they
 * are configured with. A Micronaut cache is only created when a route or a Micronaut bean first
 * uses it.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@RequiresCamelEhcache
@Requires(classes = {EhcacheComponent.class, EhcacheSyncCache.class})
@Requires(beans = CacheManager.class)
@Requires(property = EhcacheComponentCustomizer.ENABLED, notEquals = StringUtils.FALSE)
final class EhcacheComponentCustomizer implements ComponentCustomizer {

    /**
     * The property that disables the integration with Micronaut Cache for Ehcache when {@code false}.
     */
    static final String ENABLED = "micronaut.camel.ehcache.enabled";

    private static final Logger LOG = LoggerFactory.getLogger(EhcacheComponentCustomizer.class);

    private final BeanProvider<CacheManager> cacheManager;
    private final BeanProvider<EhcacheConfiguration> cacheConfigurations;
    private final BeanProvider<EhcacheSyncCache> caches;
    private final Environment environment;

    /**
     * @param cacheManager        The Ehcache cache manager of Micronaut
     * @param cacheConfigurations The configurations of {@code ehcache.caches.*}
     * @param caches              The caches of {@code ehcache.caches.*}, created when they are first used
     * @param environment         The environment
     */
    EhcacheComponentCustomizer(BeanProvider<CacheManager> cacheManager,
                               BeanProvider<EhcacheConfiguration> cacheConfigurations,
                               BeanProvider<EhcacheSyncCache> caches,
                               Environment environment) {
        this.cacheManager = cacheManager;
        this.cacheConfigurations = cacheConfigurations;
        this.caches = caches;
        this.environment = environment;
    }

    @Override
    public boolean isEnabled(String name, Component target) {
        return target instanceof EhcacheComponent;
    }

    @Override
    public void configure(String name, Component target) {
        EhcacheComponent component = (EhcacheComponent) target;
        if (component.getCacheManager() != null || component.getCacheManagerConfiguration() != null
            || component.getCacheConfigurationUri() != null
            || CamelComponentOptions.isSet(environment, name, "cacheManager", "cacheManagerConfiguration", "cacheConfigurationUri")) {
            return;
        }
        Optional<CacheManager> manager;
        try {
            manager = cacheManager.find(null);
        } catch (NonUniqueBeanException e) {
            LOG.debug("Several Ehcache cache managers and none is primary: the {} component creates its own", name);
            return;
        }
        if (manager.isEmpty()) {
            return;
        }
        Set<String> micronautCaches = cacheConfigurations.stream()
            .map(EhcacheConfiguration::getName)
            .collect(Collectors.toUnmodifiableSet());
        // the caches that Camel configures itself are not the Micronaut caches: camel-main binds the
        // caches-configurations option once the component is customized, so they are read when a route asks for a cache
        component.setCacheManager(new MicronautEhcacheCacheManager(manager.get(), micronautCaches,
            alias -> configuredByCamel(component, alias), caches));
    }

    private static boolean configuredByCamel(EhcacheComponent component, String alias) {
        Map<String, CacheConfiguration> camelCaches = component.getCachesConfigurations();
        return camelCaches != null && camelCaches.containsKey(alias);
    }
}
