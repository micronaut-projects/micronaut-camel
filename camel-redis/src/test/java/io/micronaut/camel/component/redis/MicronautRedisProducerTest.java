package io.micronaut.camel.component.redis;

import io.lettuce.core.GeoCoordinates;
import io.lettuce.core.GeoWithin;
import io.lettuce.core.api.StatefulRedisConnection;
import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.FluentProducerTemplate;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.ResolveEndpointFailedException;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "redis.timeout", value = "1s")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MicronautRedisProducerTest implements TestPropertyProvider {

    static final RedisContainer REDIS = new RedisContainer();

    private static final String VALUE = MicronautRedisHeaders.VALUE;
    private static final String VALUES = MicronautRedisHeaders.VALUES;
    private static final String START = MicronautRedisHeaders.START;
    private static final String END = MicronautRedisHeaders.END;
    private static final String FIELD = MicronautRedisHeaders.FIELD;
    private static final String KEYS = MicronautRedisHeaders.KEYS;
    private static final String DESTINATION = MicronautRedisHeaders.DESTINATION;
    private static final String TIMEOUT = MicronautRedisHeaders.TIMEOUT;

    /** The body of a message whose command returns no data. */
    private static final String UNCHANGED = "the body";

    @Inject
    CamelContext camelContext;

    @Inject
    FluentProducerTemplate producer;

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    StatefulRedisConnection<String, String> redis;

    @Override
    public Map<String, String> getProperties() {
        REDIS.start();
        return Map.of("redis.uri", REDIS.uri());
    }

    @AfterAll
    void stopRedis() {
        REDIS.stop();
    }

    @BeforeEach
    void flush() {
        redis.sync().flushall();
    }

    @Test
    void strings() {
        assertEquals(UNCHANGED, run("set?key=k", Map.of(VALUE, "Hello")));
        assertEquals("Hello", redis.sync().get("k"));
        assertEquals("Hello", run("GET?key=k", Map.of()));
        assertNull(run("get?key=missing", Map.of()));
        assertEquals(7L, run("append?key=k", Map.of(VALUE, " F")));
        assertEquals("Hell", run("getrange?key=k", Map.of(START, 0, END, 3)));
        assertEquals(UNCHANGED, run("setrange?key=k", Map.of(MicronautRedisHeaders.OFFSET, 0, VALUE, "J")));
        assertEquals("Jello F", run("getset?key=k", Map.of(VALUE, "new")));
        assertEquals(3L, run("strlen?key=k", Map.of()));
        assertEquals(false, run("setnx?key=k", Map.of(VALUE, "other")));
        assertEquals(true, run("setnx?key=n", Map.of(VALUE, 5)));
        assertEquals(6L, run("incr?key=n", Map.of()));
        assertEquals(16L, run("incrby?key=n", Map.of(VALUE, 10)));
        assertEquals(15L, run("decr?key=n", Map.of()));
        assertEquals(10L, run("decrby?key=n", Map.of(VALUE, "5")));
        assertEquals(UNCHANGED, run("setex?key=t", Map.of(VALUE, "v", TIMEOUT, 100)));
        assertTrue(redis.sync().ttl("t") > 90);
        assertEquals(UNCHANGED, run("setbit?key=b", Map.of(MicronautRedisHeaders.OFFSET, 3, VALUE, true)));
        assertEquals(true, run("getbit?key=b", Map.of(MicronautRedisHeaders.OFFSET, 3)));
        assertEquals(false, run("getbit?key=b", Map.of(MicronautRedisHeaders.OFFSET, 4)));
        assertEquals(UNCHANGED, run("mset", Map.of(VALUES, Map.of("a", "1", "b", 2))));
        assertEquals(false, run("msetnx", Map.of(VALUES, Map.of("a", "3", "c", "3"))));
        assertEquals(Arrays.asList("1", null, "2"), run("mget", Map.of(KEYS, List.of("a", "c", "b"))));
    }

    @Test
    void keys() {
        redis.sync().set("one", "1");
        redis.sync().set("two", "2");

        assertEquals(Set.of("one", "two"), run("keys", Map.of(MicronautRedisHeaders.PATTERN, "*")));
        assertTrue(Set.of("one", "two").contains(run("randomkey", Map.of())));
        assertEquals("string", run("type?key=one", Map.of()));
        assertEquals(true, run("exists?key=one", Map.of()));
        assertEquals(-1L, run("ttl?key=one", Map.of()));
        assertEquals(true, run("expire?key=one", Map.of(TIMEOUT, 100)));
        assertTrue((Long) run("ttl?key=one", Map.of()) > 90);
        assertEquals(true, run("persist?key=one", Map.of()));
        assertEquals(true, run("pexpire?key=one", Map.of(TIMEOUT, 100_000)));
        assertEquals(true, run("expireat?key=one", Map.of(MicronautRedisHeaders.TIMESTAMP, 4_000_000_000L)));
        assertEquals(true, run("pexpireat?key=one", Map.of(MicronautRedisHeaders.TIMESTAMP, 4_000_000_000_000L)));
        assertEquals(false, run("renamenx?key=one", Map.of(VALUE, "two")));
        assertEquals(UNCHANGED, run("rename?key=one", Map.of(VALUE, "three")));
        assertEquals(true, run("move?key=three", Map.of(MicronautRedisHeaders.DB, 1)));
        assertEquals(UNCHANGED, run("del", Map.of(KEYS, List.of("two", "three"))));
        assertEquals(false, run("exists?key=two", Map.of()));
        redis.sync().set("four", "4");
        assertEquals(UNCHANGED, run("del?key=four", Map.of()));
        assertNull(run("randomkey", Map.of()));
        assertEquals("PONG", run("ping", Map.of()));
        assertEquals("hi", run("echo", Map.of(VALUE, "hi")));
    }

    @Test
    void hashes() {
        assertEquals(UNCHANGED, run("hset?key=h", Map.of(FIELD, "a", VALUE, "1")));
        assertEquals(false, run("hsetnx?key=h", Map.of(FIELD, "a", VALUE, "2")));
        assertEquals(UNCHANGED, run("hmset?key=h", Map.of(VALUES, Map.of("b", "2", "c", "3"))));
        assertEquals("1", run("hget?key=h", Map.of(FIELD, "a")));
        assertEquals(true, run("hexists?key=h", Map.of(FIELD, "b")));
        assertEquals(5L, run("hincrby?key=h", Map.of(FIELD, "b", VALUE, 3)));
        assertEquals(Arrays.asList("1", null, "5"), run("hmget?key=h", Map.of(MicronautRedisHeaders.FIELDS, List.of("a", "x", "b"))));
        assertEquals(Map.of("a", "1", "b", "5", "c", "3"), run("hgetall?key=h", Map.of()));
        assertEquals(Set.of("a", "b", "c"), run("hkeys?key=h", Map.of()));
        assertEquals(Set.of("1", "5", "3"), Set.copyOf((List<?>) run("hvals?key=h", Map.of())));
        assertEquals(UNCHANGED, run("hdel?key=h", Map.of(FIELD, "c")));
        assertEquals(2L, run("hlen?key=h", Map.of()));
    }

    @Test
    void lists() {
        assertEquals(0L, run("lpushx?key=l", Map.of(VALUE, "x")));
        assertEquals(0L, run("rpushx?key=l", Map.of(VALUE, "x")));
        assertEquals(1L, run("rpush?key=l", Map.of(VALUE, "2")));
        assertEquals(2L, run("lpush?key=l", Map.of(VALUE, "1")));
        assertEquals(3L, run("linsert?key=l", Map.of(VALUE, "3", MicronautRedisHeaders.PIVOT, "2", MicronautRedisHeaders.POSITION, "AFTER")));
        assertEquals(4L, run("linsert?key=l", Map.of(VALUE, "0", MicronautRedisHeaders.PIVOT, "1", MicronautRedisHeaders.POSITION, "before")));
        assertEquals(List.of("0", "1", "2", "3"), run("lrange?key=l", Map.of(START, 0, END, -1)));
        assertEquals(4L, run("llen?key=l", Map.of()));
        assertEquals("3", run("lindex?key=l", Map.of(MicronautRedisHeaders.INDEX, 3)));
        assertEquals(UNCHANGED, run("lset?key=l", Map.of(MicronautRedisHeaders.INDEX, 3, VALUE, "9")));
        assertEquals(List.of("0", "1", "2", "9"), run("sort?key=l", Map.of()));
        assertEquals(1L, run("lrem?key=l", Map.of(MicronautRedisHeaders.COUNT, 0, VALUE, "9")));
        assertEquals(UNCHANGED, run("ltrim?key=l", Map.of(START, 1, END, -1)));
        assertEquals("2", run("rpoplpush?key=l", Map.of(DESTINATION, "m")));
        assertEquals("1", run("lpop?key=l", Map.of()));
        assertEquals("2", run("rpop?key=m", Map.of()));
        assertNull(run("rpop?key=m", Map.of()));
    }

    @Test
    void sets() {
        assertEquals(1L, run("sadd?key=s", Map.of(VALUE, "a")));
        redis.sync().sadd("s", "b", "c");
        redis.sync().sadd("t", "b", "d");

        assertEquals(3L, run("scard?key=s", Map.of()));
        assertEquals(Set.of("a", "b", "c"), run("smembers?key=s", Map.of()));
        assertEquals(true, run("sismember?key=s", Map.of(VALUE, "a")));
        assertEquals(Set.of("a", "c"), run("sdiff?key=s", Map.of(KEYS, List.of("t"))));
        assertEquals(Set.of("b"), run("sinter?key=s", Map.of(KEYS, List.of("t"))));
        assertEquals(Set.of("a", "b", "c", "d"), run("sunion?key=s", Map.of(KEYS, List.of("t"))));
        assertEquals(UNCHANGED, run("sdiffstore?key=s", Map.of(KEYS, List.of("t"), DESTINATION, "x")));
        assertEquals(Set.of("a", "c"), redis.sync().smembers("x"));
        assertEquals(UNCHANGED, run("sinterstore?key=s", Map.of(KEYS, List.of("t"), DESTINATION, "x")));
        assertEquals(Set.of("b"), redis.sync().smembers("x"));
        assertEquals(UNCHANGED, run("sunionstore?key=s", Map.of(KEYS, List.of("t"), DESTINATION, "x")));
        assertEquals(4, redis.sync().smembers("x").size());
        assertEquals(true, run("smove?key=s", Map.of(VALUE, "a", DESTINATION, "t")));
        assertEquals(1L, run("srem?key=s", Map.of(VALUE, "c")));
        assertEquals("b", run("srandmember?key=s", Map.of()));
        assertEquals("b", run("spop?key=s", Map.of()));
        assertNull(run("spop?key=s", Map.of()));
    }

    @Test
    void sortedSets() {
        String score = MicronautRedisHeaders.SCORE;
        Map<String, Object> scores = Map.of(MicronautRedisHeaders.MIN, 2, MicronautRedisHeaders.MAX, 3);
        assertEquals(true, run("zadd?key=z", Map.of(VALUE, "a", score, 1)));
        assertEquals(false, run("zadd?key=z", Map.of(VALUE, "a", score, 1.5)));
        redis.sync().zadd("z", 2, "b");
        redis.sync().zadd("z", 3, "c");

        assertEquals(3L, run("zcard?key=z", Map.of()));
        assertEquals(2L, run("zcount?key=z", scores));
        assertEquals(List.of("a", "b"), List.copyOf((Set<?>) run("zrange?key=z", Map.of(START, 0, END, 1))));
        assertEquals("{a=1.5, b=2.0, c=3.0}",
            String.valueOf(run("zrange?key=z", Map.of(START, 0, END, -1, MicronautRedisHeaders.WITHSCORE, true))));
        assertEquals("{c=3.0}", String.valueOf(run("zrevrange?key=z", Map.of(START, 0, END, 0, MicronautRedisHeaders.WITHSCORE, true))));
        assertEquals("[c, b, a]", String.valueOf(run("zrevrange?key=z", Map.of(START, 0, END, -1))));
        assertEquals("[b, c]", String.valueOf(run("zrangebyscore?key=z", scores)));
        assertEquals("[c, b]", String.valueOf(run("zrevrangebyscore?key=z", scores)));
        assertEquals(0L, run("zrank?key=z", Map.of(VALUE, "a")));
        assertEquals(2L, run("zrevrank?key=z", Map.of(VALUE, "a")));
        assertNull(run("zrank?key=z", Map.of(VALUE, "x")));
        assertEquals(2.5, run("zincrby?key=z", Map.of(VALUE, "a", MicronautRedisHeaders.INCREMENT, 1)));
        assertEquals(2.5, run("zscore?key=z", Map.of(VALUE, "a")));
        redis.sync().zadd("y", 10, "b");
        assertEquals(UNCHANGED, run("zinterstore?key=z", Map.of(KEYS, List.of("y"), DESTINATION, "x")));
        assertEquals(12, redis.sync().zscore("x", "b"));
        assertEquals(UNCHANGED, run("zunionstore?key=z", Map.of(KEYS, List.of("y"), DESTINATION, "x")));
        assertEquals(3, redis.sync().zcard("x"));
        assertEquals(1L, run("zrem?key=z", Map.of(VALUE, "a")));
        assertEquals(UNCHANGED, run("zremrangebyrank?key=z", Map.of(START, 0, END, 0)));
        assertEquals(List.of("c"), redis.sync().zrange("z", 0, -1));
        assertEquals(UNCHANGED, run("zremrangebyscore?key=z", Map.of(START, 3, END, 3)));
        assertEquals(0, redis.sync().zcard("z"));
    }

    @Test
    void places() {
        String latitude = MicronautRedisHeaders.LATITUDE;
        String longitude = MicronautRedisHeaders.LONGITUDE;
        assertEquals(1L, run("geoadd?key=g", Map.of(VALUE, "Palermo", latitude, 38.115556, longitude, 13.361389)));
        redis.sync().geoadd("g", 15.087269, 37.502669, "Catania");

        assertEquals(166_274, (Double) run("geodist?key=g", Map.of(VALUES, List.of("Palermo", "Catania"))), 1);
        assertNull(run("geodist?key=g", Map.of(VALUES, List.of("Palermo", "Rome"))));
        assertEquals(List.of("sqc8b49rny0"), run("geohash?key=g", Map.of(VALUE, "Palermo")));
        GeoCoordinates palermo = (GeoCoordinates) ((List<?>) run("geopos?key=g", Map.of(VALUE, "Palermo"))).getFirst();
        assertEquals(38.115556, palermo.getY().doubleValue(), 0.001);
        List<?> places = (List<?>) run("georadius?key=g",
            Map.of(latitude, 37, longitude, 15, MicronautRedisHeaders.RADIUS, 200_000));
        assertEquals(List.of("Catania", "Palermo"), places.stream().map(place -> ((GeoWithin<?>) place).getMember()).toList());
        List<?> closest = (List<?>) run("georadiusbymember?key=g",
            Map.of(VALUE, "Palermo", MicronautRedisHeaders.RADIUS, 200_000, MicronautRedisHeaders.COUNT, 1));
        assertEquals(List.of("Palermo"), closest.stream().map(place -> ((GeoWithin<?>) place).getMember()).toList());
    }

    @Test
    void aBlockingCommandDoesNotKeepTheOthersWaiting() throws Exception {
        run("ping", Map.of());
        long connections = connections();
        // it waits longer than the timeout of the connection, which is a second
        CompletableFuture<Object> popped = CompletableFuture.supplyAsync(() -> run("blpop?key=queue", Map.of(TIMEOUT, 20)));
        CompletableFuture<Object> unlimited = CompletableFuture.supplyAsync(() -> run("brpop?key=other", Map.of(TIMEOUT, 0)));
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (!redis.sync().info("clients").contains("blocked_clients:2")) {
                Thread.sleep(20);
            }
        });
        Thread.sleep(1500);

        assertEquals("PONG", run("ping", Map.of()));
        redis.sync().rpush("queue", "job");
        redis.sync().rpush("other", "job");

        assertEquals("job", popped.get(10, TimeUnit.SECONDS));
        assertEquals("job", unlimited.get(10, TimeUnit.SECONDS));
        assertNull(run("blpop?key=queue", Map.of(TIMEOUT, 1)));
        redis.sync().rpush("queue", "job");
        assertEquals("job", run("brpoplpush?key=queue", Map.of(TIMEOUT, 1, DESTINATION, "done")));
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            // the connections of the commands are closed
            while (connections() > connections) {
                Thread.sleep(20);
            }
        });
    }

    @Test
    void stoppingARouteEndsACommandThatWaitsWithoutALimit() throws Exception {
        run("ping", Map.of());
        long connections = connections();
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from("direct:jobs").routeId("jobs").setHeader(TIMEOUT, constant(0)).to("micronaut-redis:blpop?key=empty");
            }
        });
        CompletableFuture<Exchange> stopped = producerTemplate.asyncSend("direct:jobs", exchange -> { });
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (!redis.sync().info("clients").contains("blocked_clients:1")) {
                Thread.sleep(20);
            }
        });

        // not graceful in time, so it is forced
        camelContext.getRouteController().stopRoute("jobs", 1, TimeUnit.SECONDS);

        assertNotNull(stopped.get(10, TimeUnit.SECONDS).getException());
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (connections() > connections) {
                Thread.sleep(20);
            }
        });
        // it works again once it is started
        camelContext.getRouteController().startRoute("jobs");
        redis.sync().rpush("empty", "job");
        assertEquals("job", producerTemplate.requestBody("direct:jobs", ""));
        camelContext.getRouteController().stopRoute("jobs");
        camelContext.removeRoute("jobs");
    }

    @Test
    void theBodyIsTheDefaultValue() {
        assertNull(producer.to("micronaut-redis:set?key=text").withBody("Grüße").send().getException());
        assertEquals("Grüße", redis.sync().get("text"));

        producer.to("micronaut-redis:set?key=stream").withBody(new ByteArrayInputStream("streamed".getBytes(StandardCharsets.UTF_8))).send();
        assertEquals("streamed", redis.sync().get("stream"));

        producer.to("micronaut-redis:incrby?key=number").withBody(3).send();
        assertEquals("3", redis.sync().get("number"));
    }

    @Test
    void bytesAreStoredAsTheyAre() {
        byte[] bytes = {0, (byte) 0xff, (byte) 0xc3, 0x28};
        producer.to("micronaut-redis:set?key=bytes").withBody(bytes).send();

        assertArrayEquals(bytes, producer.to("micronaut-redis:get?key=bytes&binary=true").request(byte[].class));

        run("rpush?key=binaries", Map.of(VALUE, bytes));
        assertEquals(2L, run("linsert?key=binaries",
            Map.of(VALUE, "after", MicronautRedisHeaders.PIVOT, bytes, MicronautRedisHeaders.POSITION, "AFTER")));
        assertEquals("after", run("lindex?key=binaries", Map.of(MicronautRedisHeaders.INDEX, 1)));

        // names of keys and fields too
        run("hset", Map.of(MicronautRedisHeaders.KEY, bytes, FIELD, bytes, VALUE, "v"));
        assertEquals("v", run("hget", Map.of(MicronautRedisHeaders.KEY, bytes, FIELD, bytes)));
        assertNull(run("hget", Map.of(MicronautRedisHeaders.KEY, bytes, FIELD, new String(bytes, StandardCharsets.UTF_8))));
    }

    @Test
    void binaryNamesAreReturnedAsTheyAre() {
        // neither is valid UTF-8, so they are the same as text
        byte[] first = {(byte) 0xfe};
        byte[] second = {(byte) 0xff};
        run("hset?key=h", Map.of(FIELD, first, VALUE, "1"));
        run("hset?key=h", Map.of(FIELD, second, VALUE, "2"));

        Map<?, ?> fields = assertInstanceOf(Map.class, run("hgetall?key=h&binary=true", Map.of()));
        assertEquals(Map.of("fe", "1", "ff", "2"), fields.entrySet().stream()
            .collect(Collectors.toMap(e -> hex(e.getKey()), e -> new String((byte[]) e.getValue(), StandardCharsets.UTF_8))));
        assertEquals(Set.of("fe", "ff"), hexes(run("hkeys?key=h&binary=true", Map.of())));

        redis.sync().del("h");
        run("set", Map.of(MicronautRedisHeaders.KEY, first, VALUE, "1"));
        assertEquals("fe", hex(run("randomkey?binary=true", Map.of())));
        run("set", Map.of(MicronautRedisHeaders.KEY, second, VALUE, "2"));
        assertEquals(Set.of("fe", "ff"), hexes(run("keys?binary=true", Map.of(MicronautRedisHeaders.PATTERN, "*"))));
    }

    private static Set<String> hexes(Object names) {
        Set<?> set = assertInstanceOf(Set.class, names);
        return set.stream().map(MicronautRedisProducerTest::hex).collect(Collectors.toSet());
    }

    private static String hex(Object bytes) {
        return HexFormat.of().formatHex(assertInstanceOf(byte[].class, bytes));
    }

    @Test
    void theKeyOptionReplacesTheHeader() {
        redis.sync().set("option", "from the option");
        redis.sync().set("header", "from the header");

        assertEquals("from the option", run("get?key=option", Map.of(MicronautRedisHeaders.KEY, "header")));
        assertEquals("from the header", run("get", Map.of(MicronautRedisHeaders.KEY, "header")));
    }

    @Test
    void missingAndInvalidArgumentsFailTheExchange() {
        assertFailure("the CamelRedis.Key header or the key option", "get", Map.of(), "x");
        assertFailure("the CamelRedis.Timeout header", "setex?key=k", Map.of(), "x");
        assertFailure("the CamelRedis.Value header or a body", "set?key=k", Map.of(), null);
        assertFailure("must be BEFORE or AFTER, not between", "linsert?key=k",
            Map.of(MicronautRedisHeaders.POSITION, "between", MicronautRedisHeaders.PIVOT, "a"), "x");
        assertFailure("needs two places", "geodist?key=k", Map.of(VALUES, List.of("one")), "x");
        assertFailure("non-empty CamelRedis.Keys header", "mget", Map.of(KEYS, List.of()), "x");
        assertFailure("cannot store a java.lang.Object", "set?key=k", Map.of(), new Object());
        assertNull(redis.sync().get("k"));
    }

    @Test
    void endpointsAreValidated() {
        assertThrows(ResolveEndpointFailedException.class, () -> camelContext.getEndpoint("micronaut-redis:multi"));
        assertThrows(ResolveEndpointFailedException.class, () -> camelContext.getEndpoint("micronaut-redis:get?unknown=1"));
        assertInstanceOf(IllegalArgumentException.class, assertThrows(Exception.class,
            () -> camelContext.getEndpoint("micronaut-redis:subscribe?channels=a").createProducer()));
        assertThrows(IllegalArgumentException.class,
            () -> camelContext.getEndpoint("micronaut-redis:get").createConsumer(exchange -> { }));
        assertThrows(IllegalArgumentException.class,
            () -> camelContext.getEndpoint("micronaut-redis:subscribe").createConsumer(exchange -> { }));
        assertThrows(IllegalArgumentException.class,
            () -> camelContext.getEndpoint("micronaut-redis:subscribe?channels=a&queueSize=0").createConsumer(exchange -> { }));
    }

    private long connections() {
        return redis.sync().clientList().lines().count();
    }

    private void assertFailure(String message, String uri, Map<String, Object> headers, Object body) {
        Exchange exchange = send(uri, headers, body);
        IllegalArgumentException exception = assertInstanceOf(IllegalArgumentException.class, exchange.getException());
        assertTrue(exception.getMessage().contains(message), exception.getMessage());
    }

    private Object run(String uri, Map<String, Object> headers) {
        Exchange exchange = send(uri, headers, UNCHANGED);
        if (exchange.getException() != null) {
            throw new AssertionError(uri, exchange.getException());
        }
        return exchange.getMessage().getBody();
    }

    private Exchange send(String uri, Map<String, Object> headers, Object body) {
        return producerTemplate.send("micronaut-redis:" + uri, exchange -> {
            exchange.getIn().setBody(body);
            exchange.getIn().getHeaders().putAll(headers);
        });
    }
}
