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
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.AggregationStrategy;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.RuntimeCamelException;
import org.apache.camel.builder.AggregationStrategies;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.apache.camel.spi.AggregationRepository;
import org.apache.camel.spi.OptimisticLockingAggregationRepository.OptimisticLockingException;
import org.apache.camel.spi.RecoverableAggregationRepository;
import org.apache.camel.support.DefaultExchange;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

    @Inject
    JsonMapper jsonMapper;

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

        producerTemplate.sendBodyAndHeader("direct:grouped-body", new Order("book", 1), "basket", "grouped-b");
        producerTemplate.sendBodyAndHeader("direct:grouped-body", new Order("pen", 2), "basket", "grouped-b");
        producerTemplate.sendBodyAndHeader("direct:grouped-body", new Order("cup", 3), "basket", "grouped-b");

        aggregated.assertIsSatisfied();
        assertEquals(List.of(new Order("book", 1), new Order("pen", 2), new Order("cup", 3)),
            aggregated.getReceivedExchanges().get(0).getMessage().getBody());
    }

    @Test
    void aggregatesGroupedExchanges() throws Exception {
        MockEndpoint aggregated = camelContext.getEndpoint("mock:grouped-exchange", MockEndpoint.class);
        aggregated.expectedMessageCount(1);

        producerTemplate.sendBodyAndHeader("direct:grouped-exchange", new Order("book", 1), "basket", "grouped-c");
        producerTemplate.sendBodyAndHeader("direct:grouped-exchange", new Order("pen", 2), "basket", "grouped-c");
        producerTemplate.sendBodyAndHeader("direct:grouped-exchange", new Order("cup", 3), "basket", "grouped-c");

        aggregated.assertIsSatisfied();
        List<?> exchanges = aggregated.getReceivedExchanges().get(0).getMessage().getBody(List.class);
        assertEquals(List.of(new Order("book", 1), new Order("pen", 2), new Order("cup", 3)),
            exchanges.stream().map(exchange -> ((Exchange) exchange).getMessage().getBody()).toList());
        assertEquals(List.of("grouped-c", "grouped-c", "grouped-c"),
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

    @Inject
    JsonExchangeCodec codec;

    @Test
    void keepsTheKeysConsistentUnderConcurrentAddsAndRemoves() throws Exception {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository concurrent = new MicronautCacheAggregationRepository("concurrent", cache, codec);
        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    ThreadLocalRandom random = ThreadLocalRandom.current();
                    for (int i = 0; i < 200; i++) {
                        String key = "k" + random.nextInt(4);
                        Exchange exchange = new DefaultExchange(camelContext);
                        exchange.getMessage().setBody("v" + i);
                        if (random.nextBoolean()) {
                            concurrent.add(camelContext, key, exchange);
                        } else {
                            concurrent.remove(camelContext, key, exchange);
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        MicronautCacheAggregationRepository reloaded = new MicronautCacheAggregationRepository("concurrent", cache, codec);
        for (int k = 0; k < 4; k++) {
            String key = "k" + k;
            boolean stored = concurrent.get(camelContext, key) != null;
            assertEquals(stored, concurrent.getKeys().contains(key), "no orphaned or ghost key " + key);
            assertEquals(stored, reloaded.getKeys().contains(key), "the stored list of keys of " + key);
        }
    }

    @Test
    void aRemoveCannotInterleaveWithAnAdd() throws Exception {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository interleaved = new MicronautCacheAggregationRepository("interleaved", cache, codec);
        CountDownLatch removed = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            // once the add has stored the exchange, and before it adds the key to the list, a remove of the key runs
            cache.afterPut = key -> {
                if (key.equals("interleaved:aggregate:k")) {
                    cache.afterPut = null;
                    executor.submit(() -> {
                        interleaved.remove(camelContext, "k", new DefaultExchange(camelContext));
                        removed.countDown();
                    });
                    try {
                        removed.await(500, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            Exchange exchange = new DefaultExchange(camelContext);
            exchange.getMessage().setBody("v");

            interleaved.add(camelContext, "k", exchange);

            assertTrue(removed.await(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
        assertNull(interleaved.get(camelContext, "k"), "the remove ran after the add");
        assertFalse(interleaved.getKeys().contains("k"), "no ghost key");
    }

    @Test
    void replacesAndRemovesOnlyTheVersionThatWasRead() {
        MicronautCacheAggregationRepository optimistic = new MicronautCacheAggregationRepository("optimistic", new SlowCache(), codec);
        Exchange first = new DefaultExchange(camelContext);
        first.getMessage().setBody("first");

        optimistic.add(camelContext, "a", null, first);
        assertNotNull(first.getProperty(MicronautCacheAggregationRepository.VERSION_PROPERTY));
        assertThrows(OptimisticLockingException.class, () -> optimistic.add(camelContext, "a", null, new DefaultExchange(camelContext)));

        Exchange read = optimistic.get(camelContext, "a");
        Exchange stale = optimistic.get(camelContext, "a");
        Exchange second = new DefaultExchange(camelContext);
        second.getMessage().setBody("second");
        optimistic.add(camelContext, "a", read, second);

        Exchange lost = new DefaultExchange(camelContext);
        lost.getMessage().setBody("lost");
        assertThrows(OptimisticLockingException.class, () -> optimistic.add(camelContext, "a", stale, lost));
        assertThrows(OptimisticLockingException.class, () -> optimistic.remove(camelContext, "a", stale));
        assertEquals("second", optimistic.get(camelContext, "a").getMessage().getBody());
        assertTrue(optimistic.getKeys().contains("a"));

        optimistic.remove(camelContext, "a", optimistic.get(camelContext, "a"));
        assertNull(optimistic.get(camelContext, "a"));
        assertFalse(optimistic.getKeys().contains("a"));
    }

    @Test
    void anExchangeOfARemovedAggregationIsNoVersionOfANewOne() {
        MicronautCacheAggregationRepository optimistic = new MicronautCacheAggregationRepository("generations", new SlowCache(), codec);
        optimistic.add(camelContext, "a", null, exchange("first"));
        Exchange stale = optimistic.get(camelContext, "a");
        optimistic.remove(camelContext, "a", optimistic.get(camelContext, "a"));
        optimistic.add(camelContext, "a", null, exchange("second"));

        assertThrows(OptimisticLockingException.class, () -> optimistic.add(camelContext, "a", stale, exchange("lost")));
        assertThrows(OptimisticLockingException.class, () -> optimistic.remove(camelContext, "a", stale));
        assertEquals("second", optimistic.get(camelContext, "a").getMessage().getBody());
    }

    @Test
    void aFailedWriteOfTheKeysOfAnAddCanBeRetried() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        cache.failing = "failing:keys";

        assertThrows(IllegalStateException.class, () -> failing.add(camelContext, "k", exchange("v")));
        assertNull(failing.get(camelContext, "k"), "no exchange that is not listed");
        assertFalse(failing.getKeys().contains("k"));

        cache.failing = null;
        failing.add(camelContext, "k", exchange("v"));
        MicronautCacheAggregationRepository restarted = new MicronautCacheAggregationRepository("failing", cache, codec);
        assertTrue(restarted.getKeys().contains("k"), "the retry writes the list of keys");
        assertEquals("v", restarted.get(camelContext, "k").getMessage().getBody());
    }

    @Test
    void aFailedWriteOfTheKeysOfARemovalCanBeRetried() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        cache.failing = "failing:keys";

        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));
        assertNull(failing.get(camelContext, "k"));
        assertTrue(failing.getKeys().contains("k"), "a listed key without an exchange");

        cache.failing = null;
        failing.remove(camelContext, "k", read);
        MicronautCacheAggregationRepository restarted = new MicronautCacheAggregationRepository("failing", cache, codec);
        assertFalse(restarted.getKeys().contains("k"), "the retry writes the list of keys");
        assertEquals(read.getExchangeId(), restarted.recover(camelContext, read.getExchangeId()).getExchangeId());
    }

    @Test
    void anExchangeWhoseRemovalFailedIsNotRecovered() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        cache.failing = "failing:aggregate:k";

        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));
        assertNotNull(failing.get(camelContext, "k"), "still aggregated");
        assertFalse(failing.scan(camelContext).contains(read.getExchangeId()), "not completed too");
        assertNull(failing.recover(camelContext, read.getExchangeId()));

        cache.failing = null;
        failing.remove(camelContext, "k", read);
        assertNull(failing.get(camelContext, "k"));
        assertTrue(failing.scan(camelContext).contains(read.getExchangeId()));
        assertEquals("v", failing.recover(camelContext, read.getExchangeId()).getMessage().getBody());
    }

    @Test
    void anExchangeRemovedByAnInvalidationThatFailedAfterwardsIsRecovered() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        cache.failing = "failing:aggregate:k";
        cache.failAfterInvalidation = true;

        // as with a timeout of a remote cache that did remove the entry
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));
        assertNull(failing.get(camelContext, "k"));
        assertEquals("v", failing.recover(camelContext, read.getExchangeId()).getMessage().getBody(), "the exchange is not lost");
    }

    @Test
    void onlyTheRemovalThatFailedToUpdateTheKeysCanBeRetried() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("first"));
        Exchange stale = failing.get(camelContext, "k");
        failing.add(camelContext, "k", failing.get(camelContext, "k"), withBody(failing.get(camelContext, "k"), "second"));
        Exchange current = failing.get(camelContext, "k");
        cache.failing = "failing:keys";
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", current));
        cache.failing = null;

        assertThrows(OptimisticLockingException.class, () -> failing.remove(camelContext, "k", stale));
        failing.remove(camelContext, "k", current);
        assertFalse(failing.getKeys().contains("k"));
        assertEquals("second", failing.recover(camelContext, current.getExchangeId()).getMessage().getBody());
        assertThrows(OptimisticLockingException.class, () -> failing.remove(camelContext, "k", current), "removed once");
    }

    @Test
    void recoveryEndsARemovalThatFailedToUpdateTheKeys() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        cache.failing = "failing:keys";
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));

        assertEquals("v", failing.recover(camelContext, read.getExchangeId()).getMessage().getBody(), "whether the keys can be updated or not");
        assertThrows(OptimisticLockingException.class, () -> failing.remove(camelContext, "k", read), "recovered instead");
        cache.failing = null;
        // once the cache works again, also for an exchange that is confirmed by then
        failing.confirm(camelContext, read.getExchangeId());
        assertTrue(failing.getKeys().contains("k"));
        assertTrue(failing.scan(camelContext).isEmpty());
        assertFalse(failing.getKeys().contains("k"));
    }

    @Test
    void anExchangeWithAnInvalidVersionIsNotRemoved() {
        repository.add(camelContext, "k", exchange("v"));
        Exchange invalid = exchange("other");
        invalid.setProperty(MicronautCacheAggregationRepository.VERSION_PROPERTY, "not a version");

        assertThrows(RuntimeException.class, () -> repository.remove(camelContext, "k", invalid));
        assertNotNull(repository.get(camelContext, "k"));
    }

    @Test
    void aRemovalCanBeRetriedWhenItsExchangeCannotBeRecovered() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        cache.failing = "failing:keys";
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));
        cache.failing = null;
        String completed = "failing:completed:" + read.getExchangeId();
        Object json = cache.entries.put(completed, "1:k\nnot JSON");
        assertNotNull(json, "the entry of the completed exchange");
        assertThrows(RuntimeException.class, () -> failing.recover(camelContext, read.getExchangeId()));
        cache.entries.put(completed, json);

        failing.remove(camelContext, "k", read);

        assertFalse(failing.getKeys().contains("k"));
        assertEquals("v", failing.recover(camelContext, read.getExchangeId()).getMessage().getBody());
    }

    @Test
    void aKeyIsUsedAgainAfterARecoveryThatFailedToUpdateTheKeys() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        cache.failing = "failing:keys";
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));
        assertEquals("v", failing.recover(camelContext, read.getExchangeId()).getMessage().getBody());
        cache.failing = null;
        failing.add(camelContext, "k", exchange("next"));
        assertEquals("next", failing.get(camelContext, "k").getMessage().getBody());
        assertEquals("v", failing.recover(camelContext, read.getExchangeId()).getMessage().getBody());
    }

    @Test
    void recoveryUnlistsTheKeyOfAFailedRemoval() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        cache.failing = "failing:keys";
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));
        cache.failing = null;

        assertEquals("v", failing.recover(camelContext, read.getExchangeId()).getMessage().getBody());
        assertFalse(failing.getKeys().contains("k"));
    }

    @Test
    void recoveryUnlistsTheKeyOfAFailedRemovalAfterARestart() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        failing.add(camelContext, "other", exchange("w"));
        Exchange read = failing.get(camelContext, "k");
        cache.failing = "failing:keys";
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));

        // the cache still fails to update the keys after the restart, and then works again
        MicronautCacheAggregationRepository restarted = new MicronautCacheAggregationRepository("failing", cache, codec);
        assertEquals("v", restarted.recover(camelContext, read.getExchangeId()).getMessage().getBody());
        restarted.confirm(camelContext, read.getExchangeId());
        cache.failing = null;
        String listed = (String) cache.entries.get("failing:keys");
        assertTrue(restarted.scan(camelContext).isEmpty());
        assertEquals(Set.of("other"), restarted.getKeys());

        // restarted between the confirmation and the scan instead: no completed exchange has the key
        cache.entries.put("failing:keys", listed);
        MicronautCacheAggregationRepository again = new MicronautCacheAggregationRepository("failing", cache, codec);
        assertEquals(Set.of("k", "other"), again.getKeys());
        again.scan(camelContext);
        assertEquals(Set.of("other"), again.getKeys());
        assertEquals("w", again.get(camelContext, "other").getMessage().getBody());
    }

    @Test
    void unlistsTheKeysWithoutAnExchangeTogetherAfterARestart() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository previous = new MicronautCacheAggregationRepository("failing", cache, codec);
        for (int i = 0; i < 5; i++) {
            previous.add(camelContext, "k" + i, exchange("v" + i));
        }
        cache.entries.keySet().removeAll(Set.of("failing:aggregate:k0", "failing:aggregate:k2", "failing:aggregate:k4"));
        int writes = cache.puts.get("failing:keys");

        MicronautCacheAggregationRepository restarted = new MicronautCacheAggregationRepository("failing", cache, codec);
        restarted.scan(camelContext);

        assertEquals(Set.of("k1", "k3"), restarted.getKeys());
        assertEquals(writes + 1, cache.puts.get("failing:keys"), "one write of the list");
    }

    @Test
    void aRemovalCanBeRetriedAfterAReplacementThatIsNotStored() {
        SlowCache cache = new SlowCache();
        JsonExchangeCodec bounded = new JsonExchangeCodec(jsonMapper, List.of(), 2000, JsonExchangeCodec.DEFAULT_MAX_DEPTH);
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, bounded);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        cache.failing = "failing:keys";
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));
        cache.failing = null;
        assertThrows(RuntimeCamelException.class, () -> failing.add(camelContext, "k", exchange("x".repeat(3000))));
        assertThrows(RuntimeCamelException.class, () -> failing.add(camelContext, "k", null, exchange("x".repeat(3000))));

        failing.remove(camelContext, "k", read);

        assertFalse(failing.getKeys().contains("k"));
    }

    @Test
    void anExchangeIsNotRecoveredWhileItsRemovalIsPending() throws Exception {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        CountDownLatch invalidating = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        cache.failing = "failing:aggregate:k";
        cache.beforeInvalidate = key -> {
            if (key.equals("failing:aggregate:k")) {
                invalidating.countDown();
                await(proceed);
            }
        };
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> removal = executor.submit(() -> failing.remove(camelContext, "k", read));
            assertTrue(invalidating.await(10, TimeUnit.SECONDS));
            Future<Exchange> recovery = executor.submit(() -> failing.recover(camelContext, read.getExchangeId()));
            assertThrows(TimeoutException.class, () -> recovery.get(200, TimeUnit.MILLISECONDS), "waits for the removal");
            proceed.countDown();

            assertThrows(ExecutionException.class, () -> removal.get(10, TimeUnit.SECONDS));
            assertNull(recovery.get(10, TimeUnit.SECONDS), "still aggregated");
            assertNotNull(failing.get(camelContext, "k"));
        }
    }

    @Test
    void anExchangeWhoseRemovalIsUncertainIsRecoveredOnlyOnceItIsRemoved() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        // the cache fails to remove the entry, and then to tell whether it did
        cache.failing = "failing:aggregate:k";
        cache.beforeInvalidate = key -> cache.failReads = true;
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));
        cache.failing = null;
        cache.beforeInvalidate = null;
        cache.failReads = false;

        assertNull(failing.recover(camelContext, read.getExchangeId()), "still aggregated");
        assertFalse(failing.scan(camelContext).contains(read.getExchangeId()));
        failing.remove(camelContext, "k", failing.get(camelContext, "k"));
        assertEquals("v", failing.recover(camelContext, read.getExchangeId()).getMessage().getBody());
    }

    @Test
    void anExchangeWhoseRemovalIsUncertainIsNotRecoveredAfterARestart() {
        SlowCache cache = new SlowCache();
        // a key that needs escaping in the entry of the completed exchange
        String key = "a\\n:\nb";
        Exchange read = uncertainRemoval(cache, key);

        MicronautCacheAggregationRepository restarted = new MicronautCacheAggregationRepository("failing", cache, codec);
        assertNull(restarted.recover(camelContext, read.getExchangeId()), "still aggregated");
        assertFalse(restarted.scan(camelContext).contains(read.getExchangeId()));
        restarted.remove(camelContext, key, restarted.get(camelContext, key));
        assertEquals("v", restarted.recover(camelContext, read.getExchangeId()).getMessage().getBody());
        assertEquals("v", new MicronautCacheAggregationRepository("failing", cache, codec)
            .recover(camelContext, read.getExchangeId()).getMessage().getBody(), "removed, so completed after another restart too");
    }

    @Test
    void anExchangeWhoseRemovalIsUncertainIsNotRecoveredOnceTheAggregationContinuesAfterARestart() {
        SlowCache cache = new SlowCache();
        Exchange read = uncertainRemoval(cache, "k");
        // the entries that cannot be read do not prevent the use of the repository
        cache.entries.put("failing:completed:unknown", "unknown");
        cache.entries.put("failing:completed:malformed", "1:k\\\n{}");
        cache.entries.put("failing:completed-keys", "unknown\nmalformed\n" + cache.entries.get("failing:completed-keys"));

        MicronautCacheAggregationRepository restarted = new MicronautCacheAggregationRepository("failing", cache, codec);
        Exchange current = restarted.get(camelContext, "k");
        Exchange next = exchange("v+w");
        restarted.add(camelContext, "k", current, next);
        restarted.remove(camelContext, "k", next);

        assertNull(restarted.recover(camelContext, read.getExchangeId()), "replaced by the next exchange");
        assertEquals("v+w", restarted.recover(camelContext, next.getExchangeId()).getMessage().getBody());
    }

    /**
     * Adds an exchange, and removes it with a cache that fails to remove the entry, and then to tell whether it did.
     */
    private Exchange uncertainRemoval(SlowCache cache, String key) {
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, key, exchange("v"));
        Exchange read = failing.get(camelContext, key);
        cache.failing = "failing:aggregate:" + key;
        cache.beforeInvalidate = invalidated -> cache.failReads = true;
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, key, read));
        cache.failing = null;
        cache.beforeInvalidate = null;
        cache.failReads = false;
        return read;
    }

    @Test
    void aKeyIsListedAgainAfterAWriteOfTheKeysThatFailedAfterwards() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository failing = new MicronautCacheAggregationRepository("failing", cache, codec);
        failing.add(camelContext, "k", exchange("v"));
        Exchange read = failing.get(camelContext, "k");
        cache.failing = "failing:keys";
        cache.failAfterInvalidation = true;
        assertThrows(IllegalStateException.class, () -> failing.remove(camelContext, "k", read));
        cache.failing = null;

        failing.add(camelContext, "k", exchange("again"));

        assertTrue(new MicronautCacheAggregationRepository("failing", cache, codec).getKeys().contains("k"), "listed in the cache");
    }

    private static Exchange withBody(Exchange exchange, String body) {
        exchange.getMessage().setBody(body);
        return exchange;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void doesNotStoreAnExchangeTooLargeToBeReadBack() {
        SlowCache cache = new SlowCache();
        JsonExchangeCodec bounded = new JsonExchangeCodec(jsonMapper, List.of(), 256, JsonExchangeCodec.DEFAULT_MAX_DEPTH);
        MicronautCacheAggregationRepository limited = new MicronautCacheAggregationRepository("limited", cache, bounded);

        assertThrows(RuntimeCamelException.class, () -> limited.add(camelContext, "k", exchange("x".repeat(300))));
        assertTrue(cache.entries.isEmpty(), "nothing is stored");
        assertFalse(limited.getKeys().contains("k"));
    }

    private Exchange exchange(String body) {
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.getMessage().setBody(body);
        return exchange;
    }

    @Test
    void writesTheListOfKeysOnlyWhenItChanges() {
        SlowCache cache = new SlowCache();
        MicronautCacheAggregationRepository counted = new MicronautCacheAggregationRepository("counted", cache, codec);
        for (int i = 0; i < 50; i++) {
            Exchange exchange = new DefaultExchange(camelContext);
            exchange.getMessage().setBody("v" + i);
            counted.add(camelContext, "same", exchange);
        }
        counted.getKeys();

        assertEquals(1, cache.puts.getOrDefault("counted:keys", 0), "the key is added to the list once");
        assertEquals(1, cache.reads.getOrDefault("counted:keys", 0), "the list is read once, then mirrored in memory");
    }

    @Test
    void aggregatesWithOptimisticLocking() throws Exception {
        MockEndpoint aggregated = camelContext.getEndpoint("mock:optimistic", MockEndpoint.class);
        aggregated.expectedMessageCount(1);

        producerTemplate.sendBodyAndHeader("direct:optimistic", new Order("book", 1), "basket", "b");
        producerTemplate.sendBodyAndHeader("direct:optimistic", new Order("pen", 2), "basket", "b");

        aggregated.assertIsSatisfied();
        assertEquals(List.of(new Order("book", 1), new Order("pen", 2)), aggregated.getReceivedExchanges().get(0).getMessage().getBody());
    }

    /**
     * A cache that yields in its operations, to make concurrent repository operations interleave, and counts the
     * reads and writes of each key.
     */
    static final class SlowCache implements SyncCache<Map<Object, Object>> {
        final Map<Object, Object> entries = new ConcurrentHashMap<>();
        final Map<Object, Integer> puts = new ConcurrentHashMap<>();
        final Map<Object, Integer> reads = new ConcurrentHashMap<>();
        volatile @Nullable Consumer<Object> afterPut;
        volatile @Nullable String failing;
        volatile boolean failAfterInvalidation;
        volatile boolean failReads;
        volatile @Nullable Consumer<Object> beforeInvalidate;

        @Override
        public String getName() {
            return "slow";
        }

        @Override
        public Map<Object, Object> getNativeCache() {
            return entries;
        }

        @Override
        public <T> Optional<T> get(Object key, Argument<T> requiredType) {
            Thread.yield();
            if (failReads) {
                throw new IllegalStateException("The cache is not available");
            }
            reads.merge(key, 1, Integer::sum);
            return Optional.ofNullable(entries.get(key)).map(requiredType.getType()::cast);
        }

        @Override
        public <T> T get(Object key, Argument<T> requiredType, Supplier<T> supplier) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> Optional<T> putIfAbsent(Object key, T value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void put(Object key, Object value) {
            Thread.yield();
            if (key.equals(failing)) {
                throw new IllegalStateException("The cache is not available");
            }
            puts.merge(key, 1, Integer::sum);
            entries.put(key, value);
            Consumer<Object> hook = afterPut;
            if (hook != null) {
                hook.accept(key);
            }
        }

        @Override
        public void invalidate(Object key) {
            Thread.yield();
            Consumer<Object> hook = beforeInvalidate;
            if (hook != null) {
                hook.accept(key);
            }
            if (key.equals(failing)) {
                if (failAfterInvalidation) {
                    entries.remove(key);
                }
                throw new IllegalStateException("The cache is not available");
            }
            entries.remove(key);
        }

        @Override
        public void invalidateAll() {
            entries.clear();
        }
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

            from("direct:optimistic")
                .aggregate(header("basket"), new OrderList())
                .aggregationRepository(repository)
                .optimisticLocking()
                .completionSize(2)
                .to("mock:optimistic");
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
