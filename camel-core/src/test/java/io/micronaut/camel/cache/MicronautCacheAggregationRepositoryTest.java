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
package io.micronaut.camel.cache;

import io.micronaut.cache.SyncCache;
import io.micronaut.camel.json.JsonExchangeCodec;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.AggregationStrategy;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.apache.camel.spi.AggregationRepository;
import org.apache.camel.spi.RecoverableAggregationRepository;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The aggregation repository that stores the exchanges in a Micronaut cache as JSON.
 */
@MicronautTest
@Property(name = "spec.name", value = "MicronautCacheAggregationRepositoryTest")
@Property(name = "micronaut.caches.aggregations.maximum-size", value = "100")
class MicronautCacheAggregationRepositoryTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    RecoverableAggregationRepository repository;

    @Test
    void aggregatesSerdeableBodies() throws Exception {
        MockEndpoint aggregated = camelContext.getEndpoint("mock:aggregated", MockEndpoint.class);
        aggregated.expectedMessageCount(1);

        producerTemplate.sendBodyAndHeader("direct:aggregate", new Order("book", 1), "basket", "a");
        producerTemplate.sendBodyAndHeader("direct:aggregate", new Order("pen", 2), "basket", "a");

        aggregated.assertIsSatisfied();
        assertEquals(List.of(new Order("book", 1), new Order("pen", 2)), aggregated.getReceivedExchanges().get(0).getMessage().getBody());
    }

    @Test
    void recoversCompletedExchanges() {
        String key = UUID.randomUUID().toString();
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody(new Order("cup", 3));
        exchange.getMessage().setHeader("customer", "Fred");

        repository.add(camelContext, key, exchange);

        assertTrue(repository.getKeys().contains(key));
        Exchange stored = repository.get(camelContext, key);
        assertEquals(new Order("cup", 3), stored.getMessage().getBody());
        assertEquals("Fred", stored.getMessage().getHeader("customer"));

        repository.remove(camelContext, key, stored);

        assertNull(repository.get(camelContext, key));
        assertTrue(repository.scan(camelContext).contains(stored.getExchangeId()));
        assertEquals(new Order("cup", 3), repository.recover(camelContext, stored.getExchangeId()).getMessage().getBody());

        repository.confirm(camelContext, stored.getExchangeId());

        assertFalse(repository.scan(camelContext).contains(stored.getExchangeId()));
    }

    @Serdeable
    public record Order(String item, int quantity) {
    }

    @Factory
    @Requires(property = "spec.name", value = "MicronautCacheAggregationRepositoryTest")
    static class Repositories {

        @Singleton
        @Bean(typed = {RecoverableAggregationRepository.class, AggregationRepository.class})
        MicronautCacheAggregationRepository cache(@Named("aggregations") SyncCache<?> cache, JsonExchangeCodec codec) {
            return new MicronautCacheAggregationRepository(cache, codec);
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautCacheAggregationRepositoryTest")
    static class Routes extends RouteBuilder {

        private final AggregationRepository repository;

        Routes(AggregationRepository repository) {
            this.repository = repository;
        }

        @Override
        public void configure() {
            from("direct:aggregate")
                .aggregate(header("basket"), new OrderList())
                .aggregationRepository(repository)
                .completionSize(2)
                .to("mock:aggregated");
        }
    }

    static class OrderList implements AggregationStrategy {
        @Override
        @SuppressWarnings("unchecked")
        public Exchange aggregate(Exchange oldExchange, Exchange newExchange) {
            Order order = newExchange.getMessage().getBody(Order.class);
            if (oldExchange == null) {
                List<Order> orders = new ArrayList<>();
                orders.add(order);
                newExchange.getMessage().setBody(orders);
                return newExchange;
            }
            oldExchange.getMessage().getBody(List.class).add(order);
            return oldExchange;
        }
    }
}
