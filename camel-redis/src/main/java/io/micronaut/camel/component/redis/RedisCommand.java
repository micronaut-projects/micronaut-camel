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
import io.lettuce.core.Range;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Locale;
import java.util.function.Function;

/**
 * The commands of the {@code micronaut-redis} component. A command that returns data sets the message body to
 * it. The others leave the body as it is.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public enum RedisCommand {

    // messages
    /** Consumes the messages of channels. */
    SUBSCRIBE(null),
    /** Consumes the messages of the channels that match patterns. */
    PSUBSCRIBE(null),
    /** Publishes a message to channels. */
    PUBLISH(r -> {
        // read once, as the message may be a stream
        byte[] message = r.messageToPublish();
        for (byte[] channel : r.channels()) {
            r.await(r.redis().publish(channel, message));
        }
        return RedisRequest.NO_RESULT;
    }),

    // server
    /** Returns the value. */
    ECHO(r -> r.value(r.redis().echo(r.value()))),
    /** Returns {@code PONG}. */
    PING(r -> r.await(r.redis().ping())),

    // strings
    /** Appends to a value, and returns its length. */
    APPEND(r -> r.await(r.redis().append(r.key(), r.value()))),
    /** Subtracts one, and returns the result. */
    DECR(r -> r.await(r.redis().decr(r.key()))),
    /** Subtracts the value, and returns the result. */
    DECRBY(r -> r.await(r.redis().decrby(r.key(), r.number()))),
    /** Returns a value, or {@code null}. */
    GET(r -> r.value(r.redis().get(r.key()))),
    /** Returns whether a bit is set. */
    GETBIT(r -> r.await(r.redis().getbit(r.key(), r.required(MicronautRedisHeaders.OFFSET, Long.class))) == 1),
    /** Returns a part of a value. */
    GETRANGE(r -> r.value(r.redis().getrange(r.key(), r.start(), r.end()))),
    /** Replaces a value, and returns the previous one. */
    GETSET(r -> r.value(r.redis().getset(r.key(), r.value()))),
    /** Adds one, and returns the result. */
    INCR(r -> r.await(r.redis().incr(r.key()))),
    /** Adds the value, and returns the result. */
    INCRBY(r -> r.await(r.redis().incrby(r.key(), r.number()))),
    /** Returns the values of several keys, with {@code null} for a key that does not exist. */
    MGET(r -> r.keyValues(r.redis().mget(r.keys()))),
    /** Sets several keys. */
    MSET(r -> r.run(r.redis().mset(r.valueMap()))),
    /** Sets several keys if none exists, and returns whether it did. In a cluster, the keys must have the same hash slot. */
    MSETNX(r -> r.await(r.redis().msetnx(r.valueMapOfOneSlot()))),
    /** Sets a value. */
    SET(r -> r.run(r.redis().set(r.key(), r.value()))),
    /** Sets or clears a bit. */
    SETBIT(r -> r.run(r.redis().setbit(r.key(), r.required(MicronautRedisHeaders.OFFSET, Long.class), r.bit()))),
    /** Sets a value that expires after a timeout in seconds. */
    SETEX(r -> r.run(r.redis().setex(r.key(), r.timeout(), r.value()))),
    /** Sets a value if the key does not exist, and returns whether it did. */
    SETNX(r -> r.await(r.redis().setnx(r.key(), r.value()))),
    /** Overwrites a part of a value. */
    SETRANGE(r -> r.run(r.redis().setrange(r.key(), r.required(MicronautRedisHeaders.OFFSET, Long.class), r.value()))),
    /** Returns the length of a value. */
    STRLEN(r -> r.await(r.redis().strlen(r.key()))),

    // keys
    /** Deletes keys. */
    DEL(r -> r.run(r.redis().del(r.keys()))),
    /** Returns whether a key exists. */
    EXISTS(r -> r.await(r.redis().exists(r.key())) > 0),
    /** Sets a timeout in seconds, and returns whether the key exists. */
    EXPIRE(r -> r.await(r.redis().expire(r.key(), r.timeout()))),
    /** Sets the Unix time in seconds at which a key expires, and returns whether the key exists. */
    EXPIREAT(r -> r.await(r.redis().expireat(r.key(), r.timestamp()))),
    /** Returns the keys that match a pattern. */
    KEYS(r -> r.valueSet(r.redis().keys(r.required(MicronautRedisHeaders.PATTERN, String.class)))),
    /** Moves a key to another database, and returns whether it did. */
    MOVE(r -> r.await(r.redis().move(r.key(), r.required(MicronautRedisHeaders.DB, Integer.class)))),
    /** Removes the timeout of a key, and returns whether it did. */
    PERSIST(r -> r.await(r.redis().persist(r.key()))),
    /** Sets a timeout in milliseconds, and returns whether the key exists. */
    PEXPIRE(r -> r.await(r.redis().pexpire(r.key(), r.timeout()))),
    /** Sets the Unix time in milliseconds at which a key expires, and returns whether the key exists. */
    PEXPIREAT(r -> r.await(r.redis().pexpireat(r.key(), r.timestamp()))),
    /** Returns a key, or {@code null} if there is none. */
    RANDOMKEY(r -> r.value(r.redis().randomkey())),
    /** Renames a key to the value. */
    RENAME(r -> r.run(r.redis().rename(r.key(), r.value()))),
    /** Renames a key to the value if no such key exists, and returns whether it did. */
    RENAMENX(r -> r.await(r.redis().renamenx(r.key(), r.value()))),
    /** Returns the sorted elements of a list or set of numbers. */
    SORT(r -> r.values(r.redis().sort(r.key()))),
    /** Returns the seconds until a key expires, -1 if it does not or -2 if there is no such key. */
    TTL(r -> r.await(r.redis().ttl(r.key()))),
    /** Returns the type of a value. */
    TYPE(r -> r.await(r.redis().type(r.key()))),

    // hashes
    /** Deletes a field. */
    HDEL(r -> r.run(r.redis().hdel(r.key(), r.field()))),
    /** Returns whether a field exists. */
    HEXISTS(r -> r.await(r.redis().hexists(r.key(), r.field()))),
    /** Returns the value of a field, or {@code null}. */
    HGET(r -> r.value(r.redis().hget(r.key(), r.field()))),
    /** Returns the fields and their values. */
    HGETALL(r -> r.map(r.redis().hgetall(r.key()))),
    /** Adds the value to a field, and returns the result. */
    HINCRBY(r -> r.await(r.redis().hincrby(r.key(), r.field(), r.number()))),
    /** Returns the fields. */
    HKEYS(r -> r.valueSet(r.redis().hkeys(r.key()))),
    /** Returns the number of fields. */
    HLEN(r -> r.await(r.redis().hlen(r.key()))),
    /** Returns the values of several fields, with {@code null} for a field that does not exist. */
    HMGET(r -> r.keyValues(r.redis().hmget(r.key(), r.fields()))),
    /** Sets several fields. */
    HMSET(r -> r.run(r.redis().hmset(r.key(), r.valueMap()))),
    /** Sets a field. */
    HSET(r -> r.run(r.redis().hset(r.key(), r.field(), r.value()))),
    /** Sets a field if it does not exist, and returns whether it did. */
    HSETNX(r -> r.await(r.redis().hsetnx(r.key(), r.field(), r.value()))),
    /** Returns the values of the fields. */
    HVALS(r -> r.values(r.redis().hvals(r.key()))),

    // lists
    /** Removes the first element, waiting for one until a timeout in seconds, and returns it or {@code null}. */
    BLPOP(r -> r.keyValue(r.redis().blpop(r.timeout(), r.key())), true),
    /** Removes the last element, waiting for one until a timeout in seconds, and returns it or {@code null}. */
    BRPOP(r -> r.keyValue(r.redis().brpop(r.timeout(), r.key())), true),
    /** Moves the last element to another list, waiting for one until a timeout in seconds, and returns it or {@code null}. */
    BRPOPLPUSH(r -> r.value(r.redis().brpoplpush(r.timeout(), r.key(), r.destination())), true),
    /** Returns an element, or {@code null}. */
    LINDEX(r -> r.value(r.redis().lindex(r.key(), r.required(MicronautRedisHeaders.INDEX, Long.class)))),
    /** Inserts an element before or after another, and returns the length of the list. */
    LINSERT(r -> r.await(r.redis().linsert(r.key(), r.insertBefore(), r.pivot(), r.value()))),
    /** Returns the length of a list. */
    LLEN(r -> r.await(r.redis().llen(r.key()))),
    /** Removes the first element, and returns it or {@code null}. */
    LPOP(r -> r.value(r.redis().lpop(r.key()))),
    /** Adds the first element, and returns the length of the list. */
    LPUSH(r -> r.await(r.redis().lpush(r.key(), r.value()))),
    /** Adds the first element if the list exists, and returns its length. */
    LPUSHX(r -> r.await(r.redis().lpushx(r.key(), r.value()))),
    /** Returns a range of elements. */
    LRANGE(r -> r.values(r.redis().lrange(r.key(), r.start(), r.end()))),
    /** Removes the elements that are equal to the value, up to a count, and returns how many. */
    LREM(r -> r.await(r.redis().lrem(r.key(), r.required(MicronautRedisHeaders.COUNT, Long.class), r.value()))),
    /** Replaces an element. */
    LSET(r -> r.run(r.redis().lset(r.key(), r.required(MicronautRedisHeaders.INDEX, Long.class), r.value()))),
    /** Removes the elements outside a range. */
    LTRIM(r -> r.run(r.redis().ltrim(r.key(), r.start(), r.end()))),
    /** Removes the last element, and returns it or {@code null}. */
    RPOP(r -> r.value(r.redis().rpop(r.key()))),
    /** Moves the last element to another list, and returns it or {@code null}. */
    RPOPLPUSH(r -> r.value(r.redis().rpoplpush(r.key(), r.destination()))),
    /** Adds the last element, and returns the length of the list. */
    RPUSH(r -> r.await(r.redis().rpush(r.key(), r.value()))),
    /** Adds the last element if the list exists, and returns its length. */
    RPUSHX(r -> r.await(r.redis().rpushx(r.key(), r.value()))),

    // sets
    /** Adds an element, and returns how many were added. */
    SADD(r -> r.await(r.redis().sadd(r.key(), r.value()))),
    /** Returns the number of elements. */
    SCARD(r -> r.await(r.redis().scard(r.key()))),
    /** Returns the elements of a set that are not in others. */
    SDIFF(r -> r.valueSet(r.redis().sdiff(r.keyAndKeys()))),
    /** Stores the elements of a set that are not in others. */
    SDIFFSTORE(r -> r.run(r.redis().sdiffstore(r.destination(), r.keyAndKeys()))),
    /** Returns the elements that are in all the sets. */
    SINTER(r -> r.valueSet(r.redis().sinter(r.keyAndKeys()))),
    /** Stores the elements that are in all the sets. */
    SINTERSTORE(r -> r.run(r.redis().sinterstore(r.destination(), r.keyAndKeys()))),
    /** Returns whether the value is an element. */
    SISMEMBER(r -> r.await(r.redis().sismember(r.key(), r.value()))),
    /** Returns the elements. */
    SMEMBERS(r -> r.valueSet(r.redis().smembers(r.key()))),
    /** Moves an element to another set, and returns whether it did. */
    SMOVE(r -> r.await(r.redis().smove(r.key(), r.destination(), r.value()))),
    /** Removes a random element, and returns it or {@code null}. */
    SPOP(r -> r.value(r.redis().spop(r.key()))),
    /** Returns a random element, or {@code null}. */
    SRANDMEMBER(r -> r.value(r.redis().srandmember(r.key()))),
    /** Removes an element, and returns how many were removed. */
    SREM(r -> r.await(r.redis().srem(r.key(), r.value()))),
    /** Returns the elements that are in any of the sets. */
    SUNION(r -> r.valueSet(r.redis().sunion(r.keyAndKeys()))),
    /** Stores the elements that are in any of the sets. */
    SUNIONSTORE(r -> r.run(r.redis().sunionstore(r.destination(), r.keyAndKeys()))),

    // sorted sets
    /** Adds an element or changes its score, and returns whether it was added. */
    ZADD(r -> r.await(r.redis().zadd(r.key(), r.required(MicronautRedisHeaders.SCORE, Double.class), r.value())) > 0),
    /** Returns the number of elements. */
    ZCARD(r -> r.await(r.redis().zcard(r.key()))),
    /** Returns the number of elements with a score in a range. */
    ZCOUNT(r -> r.await(r.redis().zcount(r.key(), r.scores()))),
    /** Adds to the score of an element, and returns the result. */
    ZINCRBY(r -> r.await(r.redis().zincrby(r.key(), r.required(MicronautRedisHeaders.INCREMENT, Double.class), r.value()))),
    /** Stores the elements that are in all the sorted sets, with the sum of their scores. */
    ZINTERSTORE(r -> r.run(r.redis().zinterstore(r.destination(), r.keyAndKeys()))),
    /** Returns a range of elements by rank, with their scores if asked for. */
    ZRANGE(r -> r.withScore()
        ? r.scoredValues(r.redis().zrangeWithScores(r.key(), r.start(), r.end()))
        : r.valueSet(r.redis().zrange(r.key(), r.start(), r.end()))),
    /** Returns the elements with a score in a range. */
    ZRANGEBYSCORE(r -> r.valueSet(r.redis().zrangebyscore(r.key(), r.scores()))),
    /** Returns the rank of an element by ascending score, or {@code null}. */
    ZRANK(r -> r.await(r.redis().zrank(r.key(), r.value()))),
    /** Removes an element, and returns how many were removed. */
    ZREM(r -> r.await(r.redis().zrem(r.key(), r.value()))),
    /** Removes a range of elements by rank. */
    ZREMRANGEBYRANK(r -> r.run(r.redis().zremrangebyrank(r.key(), r.start(), r.end()))),
    /** Removes the elements with a score between the start and the end. */
    ZREMRANGEBYSCORE(r -> r.run(r.redis().zremrangebyscore(r.key(), Range.create(
        r.required(MicronautRedisHeaders.START, Double.class), r.required(MicronautRedisHeaders.END, Double.class))))),
    /** Returns a range of elements by descending rank, with their scores if asked for. */
    ZREVRANGE(r -> r.withScore()
        ? r.scoredValues(r.redis().zrevrangeWithScores(r.key(), r.start(), r.end()))
        : r.valueSet(r.redis().zrevrange(r.key(), r.start(), r.end()))),
    /** Returns the elements with a score in a range, by descending score. */
    ZREVRANGEBYSCORE(r -> r.valueSet(r.redis().zrevrangebyscore(r.key(), r.scores()))),
    /** Returns the rank of an element by descending score, or {@code null}. */
    ZREVRANK(r -> r.await(r.redis().zrevrank(r.key(), r.value()))),
    /** Returns the score of an element, or {@code null}. */
    ZSCORE(r -> r.await(r.redis().zscore(r.key(), r.value()))),
    /** Stores the elements that are in any of the sorted sets, with the sum of their scores. */
    ZUNIONSTORE(r -> r.run(r.redis().zunionstore(r.destination(), r.keyAndKeys()))),

    // places
    /** Adds a place, and returns how many were added. */
    GEOADD(r -> r.await(r.redis().geoadd(r.key(), r.longitude(), r.latitude(), r.value()))),
    /** Returns the distance between the two places of the values, in meters, or {@code null}. */
    GEODIST(RedisRequest::distance),
    /** Returns the geohash of a place. */
    GEOHASH(r -> r.await(r.redis().geohash(r.key(), r.value())).stream().map(hash -> hash.getValueOrElse(null)).toList()),
    /** Returns the coordinates of a place. */
    GEOPOS(r -> r.await(r.redis().geopos(r.key(), r.value()))),
    /** Returns the places around coordinates, the closest first. */
    GEORADIUS(r -> r.places(r.redis().georadius(r.key(), r.longitude(), r.latitude(), r.radius(), GeoArgs.Unit.m, r.closest()))),
    /** Returns the places around another, the closest first. */
    GEORADIUSBYMEMBER(r -> r.places(r.redis().georadiusbymember(r.key(), r.value(), r.radius(), GeoArgs.Unit.m, r.closest())));

    private final @Nullable Function<RedisRequest, @Nullable Object> operation;
    private final boolean blocking;

    RedisCommand(@Nullable Function<RedisRequest, @Nullable Object> operation) {
        this(operation, false);
    }

    RedisCommand(@Nullable Function<RedisRequest, @Nullable Object> operation, boolean blocking) {
        this.operation = operation;
        this.blocking = blocking;
    }

    /**
     * @param name The name of a command, in any case
     * @return The command
     */
    static RedisCommand of(String name) {
        String upperCase = name.toUpperCase(Locale.ROOT);
        return Arrays.stream(values())
            .filter(command -> command.name().equals(upperCase))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("The micronaut-redis component does not support the command '" + name + "'"));
    }

    /**
     * @return Whether consumers use the command, rather than producers
     */
    boolean isSubscription() {
        return operation == null;
    }

    /**
     * @return Whether the command keeps its connection waiting, so that no other command can use it
     */
    boolean isBlocking() {
        return blocking;
    }

    /**
     * @param request The arguments
     * @return The result, or {@link RedisRequest#NO_RESULT}
     */
    @Nullable Object execute(RedisRequest request) {
        if (operation == null) {
            throw new IllegalStateException("A producer cannot use the command " + this);
        }
        return operation.apply(request);
    }
}
