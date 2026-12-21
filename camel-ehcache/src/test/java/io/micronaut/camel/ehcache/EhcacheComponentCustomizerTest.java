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

import io.micronaut.cache.SyncCache;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.inject.qualifiers.Qualifiers;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.component.ehcache.EhcacheComponent;
import org.ehcache.CacheManager;
import org.ehcache.config.builders.CacheManagerBuilder;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * When the Ehcache component is given the cache manager of Micronaut, and how its caches are created.
 */
class EhcacheComponentCustomizerTest {

    @Test
    void aCacheConfigurationUriOfTheComponentTakesPrecedence() {
        try (ApplicationContext context = run(Map.of("camel.component.ehcache.cache-configuration-uri", "classpath:ehcache.xml"))) {
            EhcacheComponent component = context.getBean(CamelContext.class).getComponent("ehcache", EhcacheComponent.class);

            assertNull(component.getCacheManager());
            assertEquals("classpath:ehcache.xml", component.getCacheConfigurationUri());
        }
    }

    @Test
    void severalCacheManagersLeaveTheComponentAlone() {
        try (ApplicationContext context = run(Map.of("spec.name", "EhcacheComponentCustomizerTest.managers"))) {
            EhcacheComponent component = context.getBean(CamelContext.class).getComponent("ehcache", EhcacheComponent.class);

            assertNull(component.getCacheManager());
        }
    }

    @Test
    void theMicronautCachesAreCreatedWhenTheyAreFirstUsed() {
        try (ApplicationContext context = run(Map.of(
            "ehcache.caches.orders.key-type", "java.lang.String",
            "ehcache.caches.orders.value-type", "java.lang.String",
            "ehcache.caches.audit.key-type", "java.lang.String"))) {
            CamelContext camelContext = context.getBean(CamelContext.class);
            CacheManager cacheManager = context.getBean(CacheManager.class);
            EhcacheComponent component = camelContext.getComponent("ehcache", EhcacheComponent.class);

            assertInstanceOf(MicronautEhcacheCacheManager.class, component.getCacheManager());
            assertNull(cacheManager.getCache("orders", String.class, String.class));
            assertNull(cacheManager.getCache("audit", String.class, Object.class));

            // a route uses the cache before any Micronaut bean
            context.getBean(ProducerTemplate.class).sendBody("ehcache:orders?action=PUT&key=order-1", "pending");

            assertNull(cacheManager.getCache("audit", String.class, Object.class));
            SyncCache<?> orders = context.getBean(SyncCache.class, Qualifiers.byName("orders"));
            assertEquals("pending", orders.get("order-1", String.class).orElseThrow());
        }
    }

    private static ApplicationContext run(Map<String, Object> properties) {
        Map<String, Object> all = new HashMap<>(properties);
        all.putIfAbsent("spec.name", "EhcacheComponentCustomizerTest");
        return ApplicationContext.run(all);
    }

    @Factory
    @Requires(property = "spec.name", value = "EhcacheComponentCustomizerTest.managers")
    static class CacheManagers {

        /**
         * A cache manager of the application, next to the one of Micronaut Cache.
         */
        @Singleton
        @Named("other")
        @Bean(preDestroy = "close")
        CacheManager otherCacheManager() {
            return CacheManagerBuilder.newCacheManagerBuilder().build(true);
        }
    }
}
