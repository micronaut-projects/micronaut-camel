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

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.ehcache.EhcacheConstants;
import org.ehcache.CacheManager;
import org.ehcache.config.CacheConfiguration;
import org.ehcache.config.ResourceType;
import org.ehcache.config.builders.CacheConfigurationBuilder;
import org.ehcache.config.builders.ResourcePoolsBuilder;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A cache that both {@code ehcache.caches.*} and {@code camel.component.ehcache.caches-configurations} configure is
 * the cache of the explicit Camel configuration, which camel-main binds after the component is customized.
 */
@MicronautTest
@Property(name = "spec.name", value = "EhcacheCamelCacheConfigurationTest")
@Property(name = "ehcache.caches.orders.key-type", value = "java.lang.String")
@Property(name = "ehcache.caches.orders.value-type", value = "java.lang.String")
@Property(name = "ehcache.caches.orders.heap.max-entries", value = "100")
@Property(name = "camel.component.ehcache.caches-configurations[orders]", value = "#camelOrders")
class EhcacheCamelCacheConfigurationTest {

    private static final long CAMEL_HEAP_ENTRIES = 7;

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    CacheManager cacheManager;

    @Test
    void theCamelConfigurationOfACacheWins() {
        producerTemplate.sendBodyAndHeaders("direct:orders", "pending", Map.of(
            EhcacheConstants.ACTION, EhcacheConstants.ACTION_PUT,
            EhcacheConstants.KEY, "order-1"));

        CacheConfiguration<?, ?> orders = cacheManager.getRuntimeConfiguration().getCacheConfigurations().get("orders");
        assertEquals(CAMEL_HEAP_ENTRIES, orders.getResourcePools().getPoolForResource(ResourceType.Core.HEAP).getSize());
        assertEquals("pending", producerTemplate.requestBodyAndHeaders("direct:orders", null, Map.of(
            EhcacheConstants.ACTION, EhcacheConstants.ACTION_GET,
            EhcacheConstants.KEY, "order-1"), String.class));
    }

    @Factory
    @Requires(property = "spec.name", value = "EhcacheCamelCacheConfigurationTest")
    static class CamelCaches {

        @Bean
        @Singleton
        @Named("camelOrders")
        CacheConfiguration<Object, Object> camelOrders() {
            return CacheConfigurationBuilder.newCacheConfigurationBuilder(Object.class, Object.class,
                ResourcePoolsBuilder.heap(CAMEL_HEAP_ENTRIES)).build();
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "EhcacheCamelCacheConfigurationTest")
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            from("direct:orders").to("ehcache:orders");
        }
    }
}
