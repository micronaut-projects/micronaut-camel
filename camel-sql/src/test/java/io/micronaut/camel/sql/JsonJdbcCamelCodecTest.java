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
package io.micronaut.camel.sql;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.AggregationStrategy;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.AggregationStrategies;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.apache.camel.processor.aggregate.jdbc.JdbcAggregationRepository;
import org.apache.camel.spi.AggregationRepository;
import org.apache.camel.spi.RecoverableAggregationRepository;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * camel-sql's JDBC aggregation repository storing the exchanges as JSON with {@link JsonJdbcCamelCodec}.
 */
@MicronautTest
@Property(name = "spec.name", value = "JsonJdbcCamelCodecTest")
class JsonJdbcCamelCodecTest {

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
    void aggregatesGroupedBodies() throws Exception {
        MockEndpoint aggregated = camelContext.getEndpoint("mock:grouped-body", MockEndpoint.class);
        aggregated.expectedMessageCount(1);

        producerTemplate.sendBodyAndHeader("direct:grouped-body", new Order("book", 1), "basket", "b");
        producerTemplate.sendBodyAndHeader("direct:grouped-body", new Order("pen", 2), "basket", "b");
        producerTemplate.sendBodyAndHeader("direct:grouped-body", new Order("cup", 3), "basket", "b");

        aggregated.assertIsSatisfied();
        assertEquals(List.of(new Order("book", 1), new Order("pen", 2), new Order("cup", 3)),
            aggregated.getReceivedExchanges().get(0).getMessage().getBody());
    }

    @Test
    void aggregatesGroupedExchanges() throws Exception {
        MockEndpoint aggregated = camelContext.getEndpoint("mock:grouped-exchange", MockEndpoint.class);
        aggregated.expectedMessageCount(1);

        producerTemplate.sendBodyAndHeader("direct:grouped-exchange", new Order("book", 1), "basket", "c");
        producerTemplate.sendBodyAndHeader("direct:grouped-exchange", new Order("pen", 2), "basket", "c");
        producerTemplate.sendBodyAndHeader("direct:grouped-exchange", new Order("cup", 3), "basket", "c");

        aggregated.assertIsSatisfied();
        List<?> exchanges = aggregated.getReceivedExchanges().get(0).getMessage().getBody(List.class);
        assertEquals(List.of(new Order("book", 1), new Order("pen", 2), new Order("cup", 3)),
            exchanges.stream().map(exchange -> ((Exchange) exchange).getMessage().getBody()).toList());
        assertEquals(List.of("c", "c", "c"),
            exchanges.stream().map(exchange -> ((Exchange) exchange).getMessage().getHeader("basket")).toList());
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
    @Requires(property = "spec.name", value = "JsonJdbcCamelCodecTest")
    static class Repositories {

        @Singleton
        @Bean(typed = {RecoverableAggregationRepository.class, AggregationRepository.class})
        JdbcAggregationRepository jdbc(JsonJdbcCamelCodec codec) throws SQLException {
            DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:h2:mem:aggregations;DB_CLOSE_DELAY=-1", "sa", "");
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                for (String table : List.of("orders", "orders_completed")) {
                    statement.execute("CREATE TABLE IF NOT EXISTS " + table
                        + " (id VARCHAR(255) NOT NULL PRIMARY KEY, exchange BLOB NOT NULL, version BIGINT NOT NULL)");
                }
            }
            JdbcAggregationRepository repository = new JdbcAggregationRepository(new DataSourceTransactionManager(dataSource), "orders", dataSource);
            repository.setJdbcCamelCodec(codec);
            return repository;
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "JsonJdbcCamelCodecTest")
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
            from("direct:grouped-body")
                .aggregate(header("basket"), AggregationStrategies.groupedBody())
                .aggregationRepository(repository)
                .completionSize(3)
                .to("mock:grouped-body");
            from("direct:grouped-exchange")
                .aggregate(header("basket"), AggregationStrategies.groupedExchange())
                .aggregationRepository(repository)
                .completionSize(3)
                .to("mock:grouped-exchange");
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
