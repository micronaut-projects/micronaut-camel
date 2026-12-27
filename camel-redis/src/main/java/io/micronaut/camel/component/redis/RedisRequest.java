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
package io.micronaut.camel.component.redis;

import io.lettuce.core.GeoArgs;
import io.lettuce.core.GeoWithin;
import io.lettuce.core.KeyValue;
import io.lettuce.core.LettuceFutures;
import io.lettuce.core.Range;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.ScoredValue;
import io.lettuce.core.cluster.SlotHash;
import io.lettuce.core.cluster.api.async.RedisAdvancedClusterAsyncCommands;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import org.apache.camel.Exchange;
import org.apache.camel.Message;
import org.apache.camel.NoTypeConversionAvailableException;
import org.apache.camel.TypeConversionException;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Reads the arguments of a command from a message, and converts its result.
 *
 * @param endpoint     The endpoint
 * @param exchange     The exchange
 * @param redis        The commands of the connection, that of a cluster or of a single server
 * @param replyTimeout How long to wait for a reply, or zero to wait without a limit
 * @author Graeme Rocher
 * @since 1.0.0
 */
record RedisRequest(
    MicronautRedisEndpoint endpoint,
    Exchange exchange,
    RedisClusterAsyncCommands<byte[], byte[]> redis,
    Duration replyTimeout
) {

    /**
     * The result of a command that returns no data.
     */
    static final Object NO_RESULT = new Object();

    // the reply of a command

    <T> T await(RedisFuture<T> future) {
        return LettuceFutures.awaitOrCancel(future, replyTimeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    Object run(RedisFuture<?> future) {
        await(future);
        return NO_RESULT;
    }

    @Nullable Object value(RedisFuture<byte[]> future) {
        return endpoint.read(await(future));
    }

    @Nullable Object keyValue(RedisFuture<KeyValue<byte[], byte[]>> future) {
        KeyValue<byte[], byte[]> result = await(future);
        return result == null ? null : endpoint.read(result.getValueOrElse(null));
    }

    List<@Nullable Object> keyValues(RedisFuture<List<KeyValue<byte[], byte[]>>> future) {
        List<@Nullable Object> values = new ArrayList<>();
        await(future).forEach(result -> values.add(endpoint.read(result.getValueOrElse(null))));
        return values;
    }

    List<@Nullable Object> values(RedisFuture<List<byte[]>> future) {
        List<@Nullable Object> values = new ArrayList<>();
        // the elements to sort may be null
        await(future).forEach(value -> values.add(endpoint.read(value)));
        return values;
    }

    Set<@Nullable Object> valueSet(RedisFuture<? extends Collection<byte[]>> future) {
        Set<@Nullable Object> values = new LinkedHashSet<>();
        await(future).forEach(value -> values.add(endpoint.read(value)));
        return values;
    }

    Map<@Nullable Object, Double> scoredValues(RedisFuture<List<ScoredValue<byte[]>>> future) {
        Map<@Nullable Object, Double> values = new LinkedHashMap<>();
        await(future).forEach(value -> values.put(endpoint.read(value.getValue()), value.getScore()));
        return values;
    }

    Map<String, @Nullable Object> map(RedisFuture<Map<byte[], byte[]>> future) {
        Map<String, @Nullable Object> values = new LinkedHashMap<>();
        await(future).forEach((field, value) -> values.put(new String(field, StandardCharsets.UTF_8), endpoint.read(value)));
        return values;
    }

    @Nullable String string(RedisFuture<byte[]> future) {
        byte[] result = await(future);
        return result == null ? null : new String(result, StandardCharsets.UTF_8);
    }

    Set<String> strings(RedisFuture<List<byte[]>> future) {
        Set<String> strings = new LinkedHashSet<>();
        await(future).forEach(value -> strings.add(new String(value, StandardCharsets.UTF_8)));
        return strings;
    }

    List<GeoWithin<Object>> places(RedisFuture<List<GeoWithin<byte[]>>> future) {
        List<GeoWithin<Object>> places = new ArrayList<>();
        await(future).forEach(place -> places.add(
            new GeoWithin<>(endpoint.read(place.getMember()), place.getDistance(), place.getGeohash(), place.getCoordinates())));
        return places;
    }

    @Nullable Double distance() {
        List<byte[]> members = new ArrayList<>();
        for (Object member : required(MicronautRedisHeaders.VALUES, Collection.class)) {
            members.add(write(member));
        }
        if (members.size() != 2) {
            throw new IllegalArgumentException("The " + endpoint.getCommand() + " command needs two places in the "
                + MicronautRedisHeaders.VALUES + " header");
        }
        return await(redis.geodist(key(), members.get(0), members.get(1), GeoArgs.Unit.m));
    }

    // the arguments of a command

    byte[] key() {
        String key = endpoint.getKey();
        return key != null ? key.getBytes(StandardCharsets.UTF_8) : bytes(MicronautRedisHeaders.KEY);
    }

    /**
     * @return The keys, by default the only one
     */
    byte[][] keys() {
        return message().getHeader(MicronautRedisHeaders.KEYS) != null ? names(MicronautRedisHeaders.KEYS) : new byte[][] {key()};
    }

    /**
     * @return The key, and the other keys if there are any
     */
    byte[][] keyAndKeys() {
        List<byte[]> all = new ArrayList<>();
        all.add(key());
        if (message().getHeader(MicronautRedisHeaders.KEYS) != null) {
            all.addAll(List.of(names(MicronautRedisHeaders.KEYS)));
        }
        return all.toArray(byte[][]::new);
    }

    byte[] destination() {
        return bytes(MicronautRedisHeaders.DESTINATION);
    }

    byte[] field() {
        return bytes(MicronautRedisHeaders.FIELD);
    }

    byte[][] fields() {
        return names(MicronautRedisHeaders.FIELDS);
    }

    byte[][] channels() {
        List<String> channels = endpoint.channelNames();
        return channels.isEmpty()
            ? new byte[][] {bytes(MicronautRedisHeaders.CHANNEL)}
            : channels.stream().map(channel -> channel.getBytes(StandardCharsets.UTF_8)).toArray(byte[][]::new);
    }

    byte[] value() {
        return headerOrBody(MicronautRedisHeaders.VALUE);
    }

    byte[] messageToPublish() {
        return headerOrBody(MicronautRedisHeaders.MESSAGE);
    }

    Map<byte[], byte[]> valueMap() {
        Map<byte[], byte[]> values = new LinkedHashMap<>();
        Map<?, ?> source = required(MicronautRedisHeaders.VALUES, Map.class);
        source.forEach((key, value) -> values.put(write(key), write(value)));
        return values;
    }

    /**
     * Lettuce splits a command with keys of several hash slots into one for each slot, of which some may
     * set their keys while others do not.
     *
     * @return The values by key, whose keys have the same hash slot if this is a cluster
     */
    Map<byte[], byte[]> valueMapOfOneSlot() {
        Map<byte[], byte[]> values = valueMap();
        if (redis instanceof RedisAdvancedClusterAsyncCommands && values.keySet().stream().mapToInt(SlotHash::getSlot).distinct().count() > 1) {
            throw new IllegalArgumentException("The " + endpoint.getCommand() + " command needs keys of the same hash slot in a cluster,"
                + " such as {order}:1 and {order}:2");
        }
        return values;
    }

    byte[] pivot() {
        return write(required(MicronautRedisHeaders.PIVOT, Object.class));
    }

    long number() {
        Object value = message().getHeader(MicronautRedisHeaders.VALUE);
        Long number = value != null
            ? message().getHeader(MicronautRedisHeaders.VALUE, Long.class)
            : message().getBody(Long.class);
        if (number == null) {
            throw missing(MicronautRedisHeaders.VALUE + " header, or a body, with a number");
        }
        return number;
    }

    int bit() {
        Object value = message().getHeader(MicronautRedisHeaders.VALUE);
        Boolean bit = value != null
            ? message().getHeader(MicronautRedisHeaders.VALUE, Boolean.class)
            : message().getBody(Boolean.class);
        if (bit == null) {
            throw missing(MicronautRedisHeaders.VALUE + " header, or a body, with a boolean");
        }
        return bit ? 1 : 0;
    }

    long start() {
        return required(MicronautRedisHeaders.START, Long.class);
    }

    long end() {
        return required(MicronautRedisHeaders.END, Long.class);
    }

    long timeout() {
        return required(MicronautRedisHeaders.TIMEOUT, Long.class);
    }

    long timestamp() {
        return required(MicronautRedisHeaders.TIMESTAMP, Long.class);
    }

    Range<Double> scores() {
        return Range.create(required(MicronautRedisHeaders.MIN, Double.class), required(MicronautRedisHeaders.MAX, Double.class));
    }

    boolean withScore() {
        return message().getHeader(MicronautRedisHeaders.WITHSCORE, false, Boolean.class);
    }

    boolean insertBefore() {
        String position = required(MicronautRedisHeaders.POSITION, String.class);
        if ("BEFORE".equalsIgnoreCase(position)) {
            return true;
        }
        if ("AFTER".equalsIgnoreCase(position)) {
            return false;
        }
        throw new IllegalArgumentException("The " + MicronautRedisHeaders.POSITION + " header must be BEFORE or AFTER, not " + position);
    }

    double latitude() {
        return required(MicronautRedisHeaders.LATITUDE, Double.class);
    }

    double longitude() {
        return required(MicronautRedisHeaders.LONGITUDE, Double.class);
    }

    double radius() {
        return required(MicronautRedisHeaders.RADIUS, Double.class);
    }

    GeoArgs closest() {
        GeoArgs args = new GeoArgs().withDistance().withCoordinates().asc();
        Long count = message().getHeader(MicronautRedisHeaders.COUNT, Long.class);
        return count == null ? args : args.withCount(count);
    }

    byte[] bytes(String header) {
        if (message().getHeader(header) instanceof byte[] bytes) {
            return bytes;
        }
        return required(header, String.class).getBytes(StandardCharsets.UTF_8);
    }

    <T> T required(String header, Class<T> type) {
        T value = message().getHeader(header, type);
        if (value == null) {
            throw missing(header + " header" + (MicronautRedisHeaders.KEY.equals(header) ? " or the key option" : ""));
        }
        return value;
    }

    private Message message() {
        return exchange.getIn();
    }

    private byte[][] names(String header) {
        List<byte[]> names = new ArrayList<>();
        for (Object name : required(header, Collection.class)) {
            names.add(write(name));
        }
        if (names.isEmpty()) {
            throw missing("non-empty " + header + " header");
        }
        return names.toArray(byte[][]::new);
    }

    private byte[] headerOrBody(String header) {
        Object value = message().getHeader(header);
        if (value == null) {
            value = message().getBody();
        }
        if (value == null) {
            throw missing(header + " header or a body");
        }
        return write(value);
    }

    /**
     * Text and numbers are stored as UTF-8 text, as the string codec of Micronaut Redis stores them, and
     * anything else as the bytes that the type converters of Camel find for it.
     */
    private byte[] write(@Nullable Object value) {
        if (value == null) {
            throw new IllegalArgumentException("The " + endpoint.getCommand() + " command cannot store null");
        }
        if (value instanceof byte[] bytes) {
            return bytes;
        }
        if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean || value instanceof Character
            || value instanceof Enum<?>) {
            return value.toString().getBytes(StandardCharsets.UTF_8);
        }
        try {
            return exchange.getContext().getTypeConverter().mandatoryConvertTo(byte[].class, exchange, value);
        } catch (NoTypeConversionAvailableException | TypeConversionException e) {
            throw new IllegalArgumentException("The " + endpoint.getCommand() + " command cannot store a "
                + value.getClass().getName() + ": convert or marshal it to text or bytes first", e);
        }
    }

    private IllegalArgumentException missing(String argument) {
        return new IllegalArgumentException("The " + endpoint.getCommand() + " command needs the " + argument);
    }
}
