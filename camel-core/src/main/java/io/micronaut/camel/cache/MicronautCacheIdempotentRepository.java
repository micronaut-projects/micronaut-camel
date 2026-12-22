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
import org.apache.camel.api.management.ManagedOperation;
import org.apache.camel.spi.IdempotentRepository;
import org.apache.camel.support.service.ServiceSupport;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * A Camel {@link IdempotentRepository}, for the idempotent consumer EIP or the {@code file}
 * consumer, that stores the keys in a Micronaut cache: Caffeine, Redis, Hazelcast, Infinispan and
 * the other micronaut-cache implementations.
 *
 * <p>{@link SyncCache} has no conditional removal, so the repository locks a key while it adds or
 * removes it: a removal cannot invalidate a key that another thread added after the removal looked
 * the key up, for example after the cache evicted it. The repositories of the same cache share the
 * locks. The locks are local to the application; with a cache that several applications share, a key
 * one application adds while another removes it may still be invalidated.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public class MicronautCacheIdempotentRepository extends ServiceSupport implements IdempotentRepository {

    private static final int LOCK_STRIPES = 64;
    /**
     * The locks of each cache, shared by the repositories of the same cache, and released with it.
     */
    private static final Map<SyncCache<?>, Object[]> STRIPES_BY_CACHE = Collections.synchronizedMap(new WeakHashMap<>());

    private final SyncCache<?> cache;
    // the locks of the keys, a key locking the stripe its hash selects
    private final Object[] stripes;

    /**
     * @param cache The cache that stores the keys
     */
    public MicronautCacheIdempotentRepository(SyncCache<?> cache) {
        this.cache = cache;
        this.stripes = STRIPES_BY_CACHE.computeIfAbsent(cache, c -> newStripes());
    }

    @Override
    public boolean add(String key) {
        synchronized (lock(key)) {
            return cache.putIfAbsent(key, Boolean.TRUE).isEmpty();
        }
    }

    @Override
    public boolean contains(String key) {
        return cache.get(key, Boolean.class).isPresent();
    }

    @Override
    public boolean remove(String key) {
        synchronized (lock(key)) {
            boolean present = contains(key);
            if (present) {
                cache.invalidate(key);
            }
            return present;
        }
    }

    @Override
    public boolean confirm(String key) {
        return true;
    }

    @Override
    @ManagedOperation(description = "Clears the cache")
    public void clear() {
        cache.invalidateAll();
    }

    private static Object[] newStripes() {
        Object[] newStripes = new Object[LOCK_STRIPES];
        for (int i = 0; i < newStripes.length; i++) {
            newStripes[i] = new Object();
        }
        return newStripes;
    }

    private Object lock(String key) {
        return stripes[Math.floorMod(key.hashCode(), stripes.length)];
    }
}
