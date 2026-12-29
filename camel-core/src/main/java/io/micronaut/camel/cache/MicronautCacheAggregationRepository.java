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
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.RuntimeCamelException;
import org.apache.camel.spi.OptimisticLockingAggregationRepository;
import org.apache.camel.spi.RecoverableAggregationRepository;
import org.apache.camel.support.service.ServiceSupport;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * An aggregation repository that stores the exchanges being aggregated in a Micronaut cache, as JSON
 * written by a {@link JsonExchangeCodec}: Caffeine, Redis, Hazelcast, Infinispan or any other
 * Micronaut Cache implementation.
 *
 * <p>The bodies and headers can be JDK value types, collections, {@code @Serdeable} types and the
 * types the codec allows. With {@link #setUseRecovery(boolean) recovery}, which is enabled by
 * default, completed exchanges are kept in the cache until the aggregator confirms them, so that they are
 * sent again when the route fails.</p>
 *
 * <p>Each stored exchange has a version, which the exchanges read from the repository carry in the
 * {@value #VERSION_PROPERTY} property, as with camel-sql's JDBC repository. A new aggregation starts at a random
 * version, so that an exchange read from an aggregation that was removed is not a version of a new aggregation of the
 * same key. The repository supports the optimistic locking of the
 * aggregator ({@code optimisticLocking()}): {@link #add(CamelContext, String, Exchange, Exchange)} replaces an
 * exchange, and {@link #remove(CamelContext, String, Exchange)} removes it, only if the stored version is the version
 * of the exchange given, and fail with an {@link OptimisticLockingException} otherwise, so no update is lost.
 * {@link SyncCache} has no conditional operations, so the repository locks a key while it changes it: the lock is
 * local to the application, and is not held by {@link #get(CamelContext, String)} and {@link #getKeys()}. The exchange
 * and the list of keys are written one after the other, so while a key is added or removed, the list may already, or
 * still, have the key when {@code get} returns {@code null}.</p>
 *
 * <p>The repository keeps the list of its keys in the cache too, under {@code <name>:keys}, read once and then
 * mirrored in memory, and updates it from one application instance only: use a repository name per instance with a
 * shared cache, and make sure the cache does not evict the entries of the repository. A key is listed before its exchange is
 * stored, and removed from the list after its exchange: when a cache write fails, the list may have a key without an
 * exchange, which the repository ignores, but never misses an exchange, and the operation can be retried. When the
 * exchange of a completed aggregation cannot be removed, the aggregation continues and the exchange is not recovered.
 * Recovery waits while an exchange is being removed. After a restart, the repository finds the exchanges that were being
 * removed before its first change.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public class MicronautCacheAggregationRepository extends ServiceSupport implements RecoverableAggregationRepository, OptimisticLockingAggregationRepository {

    /**
     * The property of the exchanges read from the repository that holds the version of the stored exchange.
     */
    public static final String VERSION_PROPERTY = "CamelOptimisticLockVersion";

    private static final Logger LOG = LoggerFactory.getLogger(MicronautCacheAggregationRepository.class);
    private static final String DEFAULT_NAME = "aggregation";
    private static final int LOCK_STRIPES = 64;
    // the bound of the first versions, which leaves room for the versions after them
    private static final long FIRST_VERSIONS = 1L << 62;

    private final String name;
    private final SyncCache<?> cache;
    private final JsonExchangeCodec codec;
    // the locks of the aggregated keys, taken before those of the completed exchanges, never after
    private final Object[] locks = new Object[LOCK_STRIPES];
    private final Object[] completedLocks = new Object[LOCK_STRIPES];
    private final KeyIndex keys;
    private final KeyIndex completedKeys;
    // the removals that the cache failed to finish, by key: changed with the lock of the key
    private final Map<String, Removal> removals = new ConcurrentHashMap<>();
    private final Object reconciliationLock = new Object();
    private volatile boolean reconciled;
    private volatile boolean useRecovery = true;
    private volatile long recoveryInterval = 5000;
    private volatile int maximumRedeliveries;
    private volatile @Nullable String deadLetterUri;
    private volatile boolean allowSerializedHeaders;
    private volatile boolean returnOldExchange;

    /**
     * @param cache The cache that stores the exchanges
     * @param codec The codec of the exchanges
     */
    public MicronautCacheAggregationRepository(SyncCache<?> cache, JsonExchangeCodec codec) {
        this(DEFAULT_NAME, cache, codec);
    }

    /**
     * @param name  The name of the repository, which prefixes its keys in the cache
     * @param cache The cache that stores the exchanges
     * @param codec The codec of the exchanges
     */
    public MicronautCacheAggregationRepository(String name, SyncCache<?> cache, JsonExchangeCodec codec) {
        this.name = name;
        this.cache = cache;
        this.codec = codec;
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Object();
            completedLocks[i] = new Object();
        }
        this.keys = new KeyIndex(name + ":keys");
        this.completedKeys = new KeyIndex(name + ":completed-keys");
    }

    /**
     * @return The name of the repository
     */
    public String getName() {
        return name;
    }

    @Override
    public @Nullable Exchange add(CamelContext camelContext, String key, Exchange exchange) {
        reconcile();
        String cacheKey = aggregateKey(key);
        synchronized (lock(key)) {
            Stored current = stored(cacheKey);
            undoRemoval(key, current);
            Exchange old = returnOldExchange && current != null ? decode(camelContext, cacheKey, current) : null;
            String json = encode(exchange);
            // the key first: a failure then leaves a listed key without an exchange, never an exchange that is not listed
            keys.add(key);
            exchange.setProperty(VERSION_PROPERTY, store(cacheKey, current, json));
            removals.remove(key);
            return old;
        }
    }

    @Override
    public @Nullable Exchange add(CamelContext camelContext, String key, @Nullable Exchange oldExchange, Exchange newExchange)
        throws OptimisticLockingException {
        reconcile();
        String cacheKey = aggregateKey(key);
        synchronized (lock(key)) {
            Stored current = stored(cacheKey);
            if (oldExchange == null ? current != null : current == null || !current.isVersionOf(oldExchange)) {
                throw new OptimisticLockingException();
            }
            undoRemoval(key, current);
            String json = encode(newExchange);
            keys.add(key);
            newExchange.setProperty(VERSION_PROPERTY, store(cacheKey, current, json));
            removals.remove(key);
            return oldExchange;
        }
    }

    @Override
    public @Nullable Exchange get(CamelContext camelContext, String key) {
        String cacheKey = aggregateKey(key);
        Stored stored = stored(cacheKey);
        return stored != null ? decode(camelContext, cacheKey, stored) : null;
    }

    @Override
    public void remove(CamelContext camelContext, String key, Exchange exchange) throws OptimisticLockingException {
        reconcile();
        String cacheKey = aggregateKey(key);
        synchronized (lock(key)) {
            Stored current = stored(cacheKey);
            if (exchange.getProperty(VERSION_PROPERTY) != null) {
                // an exchange of the repository is removed only if it was not replaced since it was read
                Long version = exchange.getProperty(VERSION_PROPERTY, Long.class);
                Removal pending = removals.get(key);
                if (current == null && pending != null && version != null && pending.version() == version && !pending.recovered()) {
                    // removed, and completed, by an earlier call that failed to update the list of keys
                    finishRemoval(key);
                    return;
                }
                if (current == null || !current.isVersionOf(exchange)) {
                    throw new OptimisticLockingException();
                }
            }
            undoRemoval(key, current);
            String exchangeId = useRecovery ? exchange.getExchangeId() : null;
            String json = exchangeId != null ? encode(exchange) : null;
            if (current != null) {
                removals.put(key, new Removal(key, current.version(), exchangeId, false));
            }
            if (exchangeId != null && json != null) {
                // recovery waits until the exchange is either removed or still aggregated
                synchronized (completedLock(exchangeId)) {
                    complete(key, current, exchangeId, json);
                }
            } else {
                complete(key, current, null, null);
            }
            finishRemoval(key);
        }
    }

    /**
     * Stores the completed exchange of a removal, if any, and then removes the aggregated one. When the cache fails, the
     * removal stays pending, unless the exchange is still aggregated: it is then not completed.
     */
    private void complete(String key, @Nullable Stored removed, @Nullable String exchangeId, @Nullable String json) {
        String cacheKey = aggregateKey(key);
        try {
            if (exchangeId != null && json != null) {
                completedKeys.add(exchangeId);
                // with the key and version that it removes, by which a restarted application finds a removal that did not
                // finish; the exchange keeps the version it was read with, so that a failed removal can be retried
                long version = removed != null ? removed.version() : newVersion();
                cache.put(completedKey(exchangeId), version + ":" + KeyIndex.escape(key) + "\n" + json);
            }
            // the exchange before its key: a failure then leaves a listed key without an exchange
            cache.invalidate(cacheKey);
        } catch (RuntimeException e) {
            try {
                Stored current = stored(cacheKey);
                undoRemoval(key, current);
            } catch (RuntimeException unknown) {
                // it is not known whether the exchange was removed: recovery finds out
                e.addSuppressed(unknown);
            }
            throw e;
        }
    }

    private void finishRemoval(String key) {
        keys.remove(key);
        removals.remove(key);
    }

    /**
     * Undoes the pending removal of a key, if any, whose exchange is still aggregated: it is not completed too.
     *
     * @param key     The key
     * @param current The exchange that is aggregated for the key, if any
     */
    private void undoRemoval(String key, @Nullable Stored current) {
        Removal pending = removals.get(key);
        if (pending != null && pending.isUndone(current)) {
            if (pending.exchangeId() != null) {
                forgetCompleted(pending.exchangeId());
            }
            removals.remove(key);
        }
    }

    /**
     * Ends a removal whose exchange was recovered, or that did not finish before a restart: it is not to be retried, and
     * its key is no longer listed. When the cache fails, the next scan tries again.
     */
    private void endRecovered(Removal removal) {
        String key = removal.key();
        synchronized (lock(key)) {
            if (removals.get(key) != removal) {
                return;
            }
            try {
                if (stored(aggregateKey(key)) == null) {
                    keys.remove(key);
                }
                removals.remove(key);
            } catch (RuntimeException e) {
                LOG.debug("Failed to remove the key {} from the list of keys: {}", key, e.getMessage(), e);
            }
        }
    }

    private @Nullable Removal pendingRemoval(String exchangeId) {
        for (Removal removal : removals.values()) {
            if (exchangeId.equals(removal.exchangeId()) && !removal.recovered()) {
                return removal;
            }
        }
        return null;
    }

    private void forgetCompleted(String exchangeId) {
        synchronized (completedLock(exchangeId)) {
            cache.invalidate(completedKey(exchangeId));
            completedKeys.remove(exchangeId);
        }
    }

    /**
     * Finds, before the first change of the repository, the removals that did not finish before the application was
     * restarted: a completed exchange that is still aggregated, with the version that was to be removed, is not completed,
     * and a key without an exchange is no longer listed.
     */
    private void reconcile() {
        if (reconciled) {
            return;
        }
        synchronized (reconciliationLock) {
            if (reconciled) {
                return;
            }
            for (String exchangeId : completedKeys.snapshot()) {
                reconcile(exchangeId);
            }
            Set<String> absent = new LinkedHashSet<>(keys.snapshot());
            absent.removeIf(key -> cache.get(aggregateKey(key), String.class).isPresent());
            try {
                keys.removeAll(absent);
            } catch (RuntimeException e) {
                LOG.debug("Failed to remove the keys without an exchange from the list of keys: {}", e.getMessage(), e);
                // the next scan tries again
                absent.forEach(key -> removals.put(key, new Removal(key, 0, null, true)));
            }
            reconciled = true;
        }
    }

    private void reconcile(String exchangeId) {
        String completedKey = completedKey(exchangeId);
        String completed = cache.get(completedKey, String.class).orElse(null);
        if (completed == null) {
            return;
        }
        String key;
        long version;
        try {
            Stored stored = parse(completedKey, completed);
            key = stored.key();
            version = stored.version();
        } catch (RuntimeCamelException e) {
            // recovering that exchange fails, not the use of the others
            LOG.debug("Cannot read the completed exchange {}: {}", completedKey, e.getMessage(), e);
            return;
        }
        if (key == null) {
            return;
        }
        String cacheKey = aggregateKey(key);
        String current = cache.get(cacheKey, String.class).orElse(null);
        if (current != null && current.startsWith(version + "\n")) {
            forgetCompleted(exchangeId);
        }
    }

    @Override
    public void confirm(CamelContext camelContext, String exchangeId) {
        confirmWithResult(camelContext, exchangeId);
    }

    @Override
    public boolean confirmWithResult(CamelContext camelContext, String exchangeId) {
        String cacheKey = completedKey(exchangeId);
        synchronized (completedLock(exchangeId)) {
            boolean present = cache.get(cacheKey, String.class).isPresent();
            if (present) {
                cache.invalidate(cacheKey);
            }
            completedKeys.remove(exchangeId);
            return present;
        }
    }

    @Override
    public Set<String> getKeys() {
        return keys.snapshot();
    }

    @Override
    public Set<String> scan(CamelContext camelContext) {
        reconcile();
        for (Removal removal : removals.values()) {
            if (removal.recovered()) {
                endRecovered(removal);
            }
        }
        return completedKeys.snapshot();
    }

    @Override
    public @Nullable Exchange recover(CamelContext camelContext, String exchangeId) {
        reconcile();
        while (true) {
            Removal pending = pendingRemoval(exchangeId);
            if (pending != null) {
                // the lock of the key first, as a removal does
                synchronized (lock(pending.key())) {
                    if (removals.get(pending.key()) == pending) {
                        return recover(camelContext, pending);
                    }
                }
            }
            Stored stored;
            synchronized (completedLock(exchangeId)) {
                if (pendingRemoval(exchangeId) != null) {
                    // a removal failed in the meantime
                    continue;
                }
                stored = storedCompleted(exchangeId);
            }
            return stored != null ? decode(camelContext, completedKey(exchangeId), stored) : null;
        }
    }

    /**
     * Recovers the exchange of a removal that the cache failed to finish, unless it is still aggregated.
     */
    private @Nullable Exchange recover(CamelContext camelContext, Removal pending) {
        String key = pending.key();
        String exchangeId = Objects.requireNonNull(pending.exchangeId());
        undoRemoval(key, stored(aggregateKey(key)));
        Stored stored;
        synchronized (completedLock(exchangeId)) {
            stored = storedCompleted(exchangeId);
        }
        // the removal can be retried until the exchange is read
        Exchange exchange = stored != null ? decode(camelContext, completedKey(exchangeId), stored) : null;
        Removal recovered = pending.asRecovered();
        if (removals.replace(key, pending, recovered)) {
            endRecovered(recovered);
        }
        return exchange;
    }

    private @Nullable Stored storedCompleted(String exchangeId) {
        Stored stored = stored(completedKey(exchangeId));
        if (stored == null) {
            // listed by a removal that failed to store the exchange: no longer scanned
            completedKeys.remove(exchangeId);
        }
        return stored;
    }

    @Override
    public void setRecoveryInterval(long interval, TimeUnit timeUnit) {
        this.recoveryInterval = timeUnit.toMillis(interval);
    }

    @Override
    public void setRecoveryInterval(long interval) {
        this.recoveryInterval = interval;
    }

    @Override
    public long getRecoveryInterval() {
        return recoveryInterval;
    }

    @Override
    public void setUseRecovery(boolean useRecovery) {
        this.useRecovery = useRecovery;
    }

    @Override
    public boolean isUseRecovery() {
        return useRecovery;
    }

    @Override
    public void setDeadLetterUri(@Nullable String deadLetterUri) {
        this.deadLetterUri = deadLetterUri;
    }

    @Override
    public @Nullable String getDeadLetterUri() {
        return deadLetterUri;
    }

    @Override
    public void setMaximumRedeliveries(int maximumRedeliveries) {
        this.maximumRedeliveries = maximumRedeliveries;
    }

    @Override
    public int getMaximumRedeliveries() {
        return maximumRedeliveries;
    }

    /**
     * @return Whether the headers of {@code @Serdeable} and allowed types are stored, besides those of JDK value types
     */
    public boolean isAllowSerializedHeaders() {
        return allowSerializedHeaders;
    }

    /**
     * @param allowSerializedHeaders Whether to store the headers of {@code @Serdeable} and allowed types, besides those
     *                               of JDK value types
     */
    public void setAllowSerializedHeaders(boolean allowSerializedHeaders) {
        this.allowSerializedHeaders = allowSerializedHeaders;
    }

    /**
     * @return Whether {@link #add(CamelContext, String, Exchange)} reads and returns the exchange it replaces
     */
    public boolean isReturnOldExchange() {
        return returnOldExchange;
    }

    /**
     * @param returnOldExchange Whether {@link #add(CamelContext, String, Exchange)} reads and returns the exchange it replaces
     */
    public void setReturnOldExchange(boolean returnOldExchange) {
        this.returnOldExchange = returnOldExchange;
    }

    /**
     * @return The JSON of an exchange, which fails before anything is stored when the exchange cannot be stored, or is
     * larger than the maximum size of the codec
     */
    private String encode(Exchange exchange) {
        try {
            return codec.encodeToString(exchange, allowSerializedHeaders);
        } catch (IOException e) {
            throw new RuntimeCamelException("Cannot store the exchange " + exchange.getExchangeId() + " in the repository " + name, e);
        }
    }

    /**
     * Stores an exchange with the version after the current one. A new aggregation starts at a random version, so
     * that an exchange read from a removed aggregation is not a version of a new aggregation of the same key.
     *
     * @return The version of the stored exchange
     */
    private long store(String cacheKey, @Nullable Stored current, String json) {
        long version = current != null ? current.version() + 1 : newVersion();
        cache.put(cacheKey, version + "\n" + json);
        return version;
    }

    private static long newVersion() {
        return ThreadLocalRandom.current().nextLong(1, FIRST_VERSIONS);
    }

    private @Nullable Stored stored(String cacheKey) {
        String value = cache.get(cacheKey, String.class).orElse(null);
        return value != null ? parse(cacheKey, value) : null;
    }

    private Stored parse(String cacheKey, String value) {
        int separator = value.indexOf('\n');
        try {
            if (separator > 0) {
                String header = value.substring(0, separator);
                String json = value.substring(separator + 1);
                int keySeparator = header.indexOf(':');
                return keySeparator < 0
                    ? new Stored(Long.parseLong(header), null, json)
                    : new Stored(Long.parseLong(header, 0, keySeparator, 10), KeyIndex.unescape(header.substring(keySeparator + 1)), json);
            }
        } catch (IllegalArgumentException e) {
            // not a versioned entry, or not of a key
        }
        throw new RuntimeCamelException("The entry " + cacheKey + " of the repository " + name + " is not a stored exchange");
    }

    private Exchange decode(CamelContext camelContext, String cacheKey, Stored stored) {
        try {
            Exchange exchange = codec.decode(camelContext, stored.json());
            exchange.setProperty(VERSION_PROPERTY, stored.version());
            return exchange;
        } catch (IOException e) {
            throw new RuntimeCamelException("Cannot read the exchange " + cacheKey + " of the repository " + name, e);
        }
    }

    private Object lock(String key) {
        return locks[Math.floorMod(key.hashCode(), locks.length)];
    }

    private Object completedLock(String exchangeId) {
        return completedLocks[Math.floorMod(exchangeId.hashCode(), completedLocks.length)];
    }

    private String aggregateKey(String key) {
        return name + ":aggregate:" + key;
    }

    private String completedKey(String exchangeId) {
        return name + ":completed:" + exchangeId;
    }

    /**
     * A stored exchange and its version.
     *
     * @param version The version, or for a completed exchange that of the aggregated exchange it removes
     * @param key     The key of a completed exchange
     * @param json    The exchange
     */
    private record Stored(long version, @Nullable String key, String json) {

        boolean isVersionOf(Exchange exchange) {
            Long expected = exchange.getProperty(VERSION_PROPERTY, Long.class);
            return expected != null && expected == version;
        }
    }

    /**
     * The removal of an aggregated exchange.
     *
     * @param key        The key
     * @param version    The version of the exchange that is removed
     * @param exchangeId The ID of the completed exchange, with recovery
     * @param recovered  Whether the completed exchange was recovered
     */
    private record Removal(String key, long version, @Nullable String exchangeId, boolean recovered) {

        /**
         * @return Whether the exchange that is aggregated for the key is the one that was to be removed
         */
        boolean isUndone(@Nullable Stored current) {
            return current != null && current.version() == version;
        }

        Removal asRecovered() {
            return new Removal(key, version, exchangeId, true);
        }
    }

    /**
     * A list of keys stored in the cache, read from the cache once and then kept in memory, so that adding a key
     * that is already present, the common case of an aggregation, reads and writes nothing.
     */
    private final class KeyIndex {

        private final String cacheKey;
        private @Nullable Set<String> keys;

        KeyIndex(String cacheKey) {
            this.cacheKey = cacheKey;
        }

        // the keys in memory change once the cache has the new list: after a failed write, which may have changed the
        // list or not, they are read again

        synchronized void add(String key) {
            Set<String> current = load();
            if (!current.contains(key)) {
                Set<String> next = new LinkedHashSet<>(current);
                next.add(key);
                write(next);
                keys = next;
            }
        }

        void remove(String key) {
            removeAll(Set.of(key));
        }

        synchronized void removeAll(Set<String> removed) {
            Set<String> next = new LinkedHashSet<>(load());
            if (next.removeAll(removed)) {
                write(next);
                keys = next;
            }
        }

        synchronized Set<String> snapshot() {
            return Collections.unmodifiableSet(new LinkedHashSet<>(load()));
        }

        private Set<String> load() {
            Set<String> current = keys;
            if (current == null) {
                current = read(cache.get(cacheKey, String.class).orElse(""));
                keys = current;
            }
            return current;
        }

        private void write(Set<String> current) {
            keys = null;
            if (current.isEmpty()) {
                cache.invalidate(cacheKey);
            } else {
                StringBuilder index = new StringBuilder();
                for (String key : current) {
                    index.append(escape(key)).append('\n');
                }
                cache.put(cacheKey, index.toString());
            }
        }

        static String escape(String key) {
            return key.replace("\\", "\\\\").replace("\n", "\\n");
        }

        static String unescape(String escaped) {
            Set<String> keys = read(escaped + "\n");
            if (keys.isEmpty()) {
                throw new IllegalArgumentException("The key ends with an escape character");
            }
            return keys.iterator().next();
        }

        private static Set<String> read(String index) {
            Set<String> keys = new LinkedHashSet<>();
            StringBuilder key = new StringBuilder();
            boolean escaped = false;
            for (int i = 0; i < index.length(); i++) {
                char c = index.charAt(i);
                if (escaped) {
                    key.append(c == 'n' ? '\n' : c);
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '\n') {
                    keys.add(key.toString());
                    key.setLength(0);
                } else {
                    key.append(c);
                }
            }
            return keys;
        }
    }
}
