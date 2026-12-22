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
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MicronautCacheIdempotentRepositoryTest {

    @Test
    void addContainsAndRemove() {
        MicronautCacheIdempotentRepository repository = new MicronautCacheIdempotentRepository(new MapCache());

        assertTrue(repository.add("1"));
        assertFalse(repository.add("1"));
        assertTrue(repository.contains("1"));
        assertTrue(repository.remove("1"));
        assertFalse(repository.remove("1"));
        assertFalse(repository.contains("1"));
    }

    @Test
    void aRemovalDoesNotInvalidateAKeyAddedConcurrently() throws Exception {
        MapCache cache = new MapCache();
        MicronautCacheIdempotentRepository repository = new MicronautCacheIdempotentRepository(cache);
        removalKeepsAKeyAddedConcurrently(cache, repository, repository);
    }

    @Test
    void repositoriesOfTheSameCacheShareTheirLocks() throws Exception {
        MapCache cache = new MapCache();
        removalKeepsAKeyAddedConcurrently(cache,
            new MicronautCacheIdempotentRepository(cache), new MicronautCacheIdempotentRepository(cache));
    }

    private static void removalKeepsAKeyAddedConcurrently(MapCache cache, MicronautCacheIdempotentRepository remover,
                                                          MicronautCacheIdempotentRepository adder) throws Exception {
        adder.add("order-1");

        // the removal looks the key up, then waits before it invalidates it
        cache.pauseNextLookup();
        FutureTask<Boolean> removal = new FutureTask<>(() -> remover.remove("order-1"));
        new Thread(removal, "remover").start();
        assertTrue(cache.lookedUp.await(10, TimeUnit.SECONDS));

        // meanwhile the cache evicts the key and another thread adds it again
        cache.map.remove("order-1");
        FutureTask<Boolean> addition = new FutureTask<>(() -> adder.add("order-1"));
        Thread adding = new Thread(addition, "adder");
        adding.start();
        awaitBlocked(adding);

        cache.resume.countDown();
        assertTrue(removal.get(10, TimeUnit.SECONDS));
        assertTrue(addition.get(10, TimeUnit.SECONDS));
        assertTrue(adder.contains("order-1"), "the key added after the removal looked it up is kept");
    }

    /**
     * Waits until the thread of the addition waits for the lock of its key, which the removal holds: an addition
     * that finishes first did not wait for the removal.
     */
    private static void awaitBlocked(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (thread.getState() != Thread.State.BLOCKED) {
            assertTrue(thread.isAlive(), "the addition finished without waiting for the removal");
            assertTrue(System.nanoTime() < deadline, "the addition never waited for the removal");
            Thread.sleep(1);
        }
    }

    /**
     * A cache on a map whose next lookup can wait, after reading the value, until it is resumed.
     */
    private static final class MapCache implements SyncCache<Map<Object, Object>> {

        final Map<Object, Object> map = new ConcurrentHashMap<>();
        final CountDownLatch lookedUp = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        private volatile boolean pause;

        void pauseNextLookup() {
            pause = true;
        }

        @Override
        public String getName() {
            return "test";
        }

        @Override
        public Map<Object, Object> getNativeCache() {
            return map;
        }

        @Override
        public <T> Optional<T> get(Object key, Argument<T> requiredType) {
            Optional<T> value = Optional.ofNullable(map.get(key))
                .flatMap(v -> ConversionService.SHARED.convert(v, requiredType));
            if (pause) {
                pause = false;
                lookedUp.countDown();
                try {
                    resume.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return value;
        }

        @Override
        public <T> T get(Object key, Argument<T> requiredType, Supplier<T> supplier) {
            return get(key, requiredType).orElseGet(supplier);
        }

        @Override
        public <T> Optional<T> putIfAbsent(Object key, T value) {
            @SuppressWarnings("unchecked")
            T existing = (T) map.putIfAbsent(key, value);
            return Optional.ofNullable(existing);
        }

        @Override
        public void put(Object key, Object value) {
            map.put(key, value);
        }

        @Override
        public void invalidate(Object key) {
            map.remove(key);
        }

        @Override
        public void invalidateAll() {
            map.clear();
        }
    }
}
