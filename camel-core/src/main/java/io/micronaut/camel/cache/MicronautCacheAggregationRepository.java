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

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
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
 * {@value #VERSION_PROPERTY} property, as with camel-sql's JDBC repository. A key is added, replaced and removed
 * atomically, with its entry in the list of keys, and the repository supports the optimistic locking of the
 * aggregator ({@code optimisticLocking()}): {@link #add(CamelContext, String, Exchange, Exchange)} replaces an
 * exchange, and {@link #remove(CamelContext, String, Exchange)} removes it, only if the stored version is the version
 * of the exchange given, and fail with an {@link OptimisticLockingException} otherwise, so no update is lost.
 * {@link SyncCache} has no conditional operations, so the repository locks a key while it changes it: the lock is
 * local to the application.</p>
 *
 * <p>The repository keeps the list of its keys in the cache too, under {@code <name>:keys}, read once and then
 * mirrored in memory, and updates it from one application instance only: use a repository name per instance with a
 * shared cache, and make sure the cache does not evict the entries of the repository.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public class MicronautCacheAggregationRepository extends ServiceSupport implements RecoverableAggregationRepository, OptimisticLockingAggregationRepository {

    /**
     * The property of the exchanges read from the repository that holds the version of the stored exchange.
     */
    public static final String VERSION_PROPERTY = "CamelOptimisticLockVersion";

    private static final String DEFAULT_NAME = "aggregation";
    private static final int LOCK_STRIPES = 64;

    private final String name;
    private final SyncCache<?> cache;
    private final JsonExchangeCodec codec;
    // the locks of the aggregated keys, taken before those of the completed exchanges, never after
    private final Object[] locks = new Object[LOCK_STRIPES];
    private final Object[] completedLocks = new Object[LOCK_STRIPES];
    private final KeyIndex keys;
    private final KeyIndex completedKeys;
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
        String cacheKey = aggregateKey(key);
        synchronized (lock(key)) {
            Stored current = stored(cacheKey);
            Exchange old = returnOldExchange && current != null ? decode(camelContext, cacheKey, current) : null;
            store(cacheKey, current, exchange);
            keys.add(key);
            return old;
        }
    }

    @Override
    public @Nullable Exchange add(CamelContext camelContext, String key, @Nullable Exchange oldExchange, Exchange newExchange)
        throws OptimisticLockingException {
        String cacheKey = aggregateKey(key);
        synchronized (lock(key)) {
            Stored current = stored(cacheKey);
            if (oldExchange == null ? current != null : current == null || !current.isVersionOf(oldExchange)) {
                throw new OptimisticLockingException();
            }
            store(cacheKey, current, newExchange);
            keys.add(key);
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
        String cacheKey = aggregateKey(key);
        synchronized (lock(key)) {
            if (exchange.getProperty(VERSION_PROPERTY) != null) {
                // an exchange of the repository is removed only if it was not replaced since it was read
                Stored current = stored(cacheKey);
                if (current == null || !current.isVersionOf(exchange)) {
                    throw new OptimisticLockingException();
                }
            }
            if (useRecovery) {
                String exchangeId = exchange.getExchangeId();
                synchronized (completedLock(exchangeId)) {
                    store(completedKey(exchangeId), null, exchange);
                    completedKeys.add(exchangeId);
                }
            }
            cache.invalidate(cacheKey);
            keys.remove(key);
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
        return completedKeys.snapshot();
    }

    @Override
    public @Nullable Exchange recover(CamelContext camelContext, String exchangeId) {
        String cacheKey = completedKey(exchangeId);
        Stored stored = stored(cacheKey);
        return stored != null ? decode(camelContext, cacheKey, stored) : null;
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
     * Stores an exchange with the version after the current one, which the exchange then carries.
     */
    private void store(String cacheKey, @Nullable Stored current, Exchange exchange) {
        long version = current != null ? current.version() + 1 : 1;
        String json;
        try {
            json = codec.encodeToString(exchange, allowSerializedHeaders);
        } catch (IOException e) {
            throw new RuntimeCamelException("Cannot store the exchange " + exchange.getExchangeId() + " in the repository " + name, e);
        }
        cache.put(cacheKey, version + "\n" + json);
        exchange.setProperty(VERSION_PROPERTY, version);
    }

    private @Nullable Stored stored(String cacheKey) {
        String value = cache.get(cacheKey, String.class).orElse(null);
        if (value == null) {
            return null;
        }
        int separator = value.indexOf('\n');
        try {
            if (separator > 0) {
                return new Stored(Long.parseLong(value, 0, separator, 10), value.substring(separator + 1));
            }
        } catch (NumberFormatException e) {
            // not a versioned entry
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
     * @param version The version
     * @param json    The exchange
     */
    private record Stored(long version, String json) {

        boolean isVersionOf(Exchange exchange) {
            Long expected = exchange.getProperty(VERSION_PROPERTY, Long.class);
            return expected != null && expected == version;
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

        synchronized void add(String key) {
            Set<String> current = load();
            if (current.add(key)) {
                write(current);
            }
        }

        synchronized void remove(String key) {
            Set<String> current = load();
            if (current.remove(key)) {
                write(current);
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
            if (current.isEmpty()) {
                cache.invalidate(cacheKey);
            } else {
                StringBuilder index = new StringBuilder();
                for (String key : current) {
                    index.append(key.replace("\\", "\\\\").replace("\n", "\\n")).append('\n');
                }
                cache.put(cacheKey, index.toString());
            }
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
