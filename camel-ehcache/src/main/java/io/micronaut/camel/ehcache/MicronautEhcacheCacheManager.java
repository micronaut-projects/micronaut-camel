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
import io.micronaut.context.BeanProvider;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.ehcache.Cache;
import org.ehcache.CacheManager;
import org.ehcache.Status;
import org.ehcache.config.Builder;
import org.ehcache.config.CacheConfiguration;
import org.ehcache.config.Configuration;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The cache manager of Micronaut Cache for Ehcache, as the Camel Ehcache component sees it. A cache
 * of {@code ehcache.caches.*} is created by Micronaut, with its configuration, when a route first
 * asks for it, so that the Micronaut caches are not all created when the component is, and the
 * Micronaut cache bean never finds a cache that Camel created first. The other caches are those of
 * the cache manager, created by Camel as without Micronaut.
 *
 * <p>The lifecycle of the cache manager belongs to Micronaut: {@link #init()} and {@link #close()}
 * do nothing.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class MicronautEhcacheCacheManager implements CacheManager {

    private final CacheManager cacheManager;
    private final Set<String> micronautCaches;
    private final Predicate<String> configuredByCamel;
    private final BeanProvider<EhcacheSyncCache> caches;

    /**
     * @param cacheManager      The cache manager of Micronaut
     * @param micronautCaches   The names of the caches of {@code ehcache.caches.*}
     * @param configuredByCamel Whether Camel configures a cache itself, which is then not the Micronaut cache
     * @param caches            The Micronaut cache beans
     */
    MicronautEhcacheCacheManager(CacheManager cacheManager, Set<String> micronautCaches,
                                 Predicate<String> configuredByCamel, BeanProvider<EhcacheSyncCache> caches) {
        this.cacheManager = cacheManager;
        this.micronautCaches = micronautCaches;
        this.configuredByCamel = configuredByCamel;
        this.caches = caches;
    }

    /**
     * @return The cache manager of Micronaut
     */
    CacheManager getCacheManager() {
        return cacheManager;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <K, V> @Nullable Cache<K, V> getCache(String alias, Class<K> keyType, Class<V> valueType) {
        if (micronautCaches.contains(alias) && !configuredByCamel.test(alias)) {
            // the Micronaut cache, with the key and value types of its configuration
            Optional<EhcacheSyncCache> cache = caches.find(Qualifiers.byName(alias));
            if (cache.isPresent()) {
                return (Cache<K, V>) cache.get().getNativeCache();
            }
        }
        return cacheManager.getCache(alias, keyType, valueType);
    }

    @Override
    public <K, V> Cache<K, V> createCache(String alias, CacheConfiguration<K, V> config) {
        return cacheManager.createCache(alias, config);
    }

    @Override
    public <K, V> Cache<K, V> createCache(String alias, Builder<? extends CacheConfiguration<K, V>> configBuilder) {
        return cacheManager.createCache(alias, configBuilder);
    }

    @Override
    public void removeCache(String alias) {
        cacheManager.removeCache(alias);
    }

    @Override
    public void init() {
        // initialized by Micronaut
    }

    @Override
    public void close() {
        // closed by Micronaut
    }

    @Override
    public Status getStatus() {
        return cacheManager.getStatus();
    }

    @Override
    public Configuration getRuntimeConfiguration() {
        return cacheManager.getRuntimeConfiguration();
    }
}
