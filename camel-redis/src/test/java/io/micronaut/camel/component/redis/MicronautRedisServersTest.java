package io.micronaut.camel.component.redis;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.Consumer;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.support.LifecycleStrategySupport;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Selects a server, or a cluster, of Micronaut Redis.
 */
class MicronautRedisServersTest {

    @Test
    void theServerOptionSelectsANamedServer() throws Exception {
        try (RedisContainer first = new RedisContainer(); RedisContainer second = new RedisContainer()) {
            first.start();
            second.start();
            try (ApplicationContext context = ApplicationContext.run(Map.of(
                "redis.uri", first.uri(), "redis.servers.second.uri", second.uri()))) {
                ProducerTemplate producer = context.getBean(CamelContext.class).createProducerTemplate();
                producer.sendBody("micronaut-redis:set?key=k", "on the first");
                producer.sendBody("micronaut-redis:set?key=k&server=second", "on the second");

                assertEquals("on the first", first.cli("GET", "k"));
                assertEquals("on the second", second.cli("GET", "k"));
                CamelExecutionException failure = assertThrows(CamelExecutionException.class,
                    () -> producer.requestBody("micronaut-redis:get?key=k&server=third", ""));
                assertTrue(failure.getCause().getMessage().contains("no Micronaut Redis server named 'third'"));
            }
            try (ApplicationContext context = ApplicationContext.run(Map.of("redis.servers.second.uri", second.uri()))) {
                ProducerTemplate producer = context.getBean(CamelContext.class).createProducerTemplate();
                assertEquals("on the second", producer.requestBody("micronaut-redis:get?key=k&server=second", ""));
            }
        }
    }

    @Test
    void routesUseACluster() throws Exception {
        try (RedisContainer node = new RedisContainer("redis-server", "--cluster-enabled", "yes")) {
            node.start();
            // the address that the client gets from the cluster
            String host = node.getHost().equals("localhost") ? "127.0.0.1" : node.getHost();
            node.cli("CONFIG", "SET", "cluster-announce-ip", host);
            node.cli("CONFIG", "SET", "cluster-announce-port", String.valueOf(node.getMappedPort(6379)));
            node.cli("CLUSTER", "ADDSLOTSRANGE", "0", "16383");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!node.cli("CLUSTER", "INFO").contains("cluster_state:ok") && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            BlockingQueue<String> received = new LinkedBlockingQueue<>();
            try (ApplicationContext context = ApplicationContext.run(Map.of("redis.uris", List.of(node.uri())))) {
                CamelContext camelContext = context.getBean(CamelContext.class);
                camelContext.addRoutes(new RouteBuilder() {
                    @Override
                    public void configure() {
                        from("micronaut-redis:subscribe?channels=orders").process(e -> received.add(e.getIn().getBody(String.class)));
                    }
                });
                ProducerTemplate producer = camelContext.createProducerTemplate();
                // keys of different slots
                producer.sendBodyAndHeader("micronaut-redis:mset", null, MicronautRedisHeaders.VALUES, Map.of("a", "1", "b", "2"));
                assertEquals(List.of("1", "2"), producer.requestBodyAndHeader("micronaut-redis:mget", null,
                    MicronautRedisHeaders.KEYS, List.of("a", "b")));
                // they would be set without the other
                CamelExecutionException failure = assertThrows(CamelExecutionException.class, () -> producer.requestBodyAndHeader(
                    "micronaut-redis:msetnx", null, MicronautRedisHeaders.VALUES, Map.of("a", "3", "c", "3")));
                assertTrue(failure.getCause().getMessage().contains("keys of the same hash slot"), failure.getCause().getMessage());
                assertEquals("1", node.cli("GET", "a"));
                assertEquals("0", node.cli("EXISTS", "c"));
                assertEquals(true, producer.requestBodyAndHeader("micronaut-redis:msetnx", null,
                    MicronautRedisHeaders.VALUES, Map.of("{order}:1", "1", "{order}:2", "2")));
                producer.sendBody("micronaut-redis:rpush?key=list", "job");
                assertEquals("job", producer.requestBodyAndHeader("micronaut-redis:blpop?key=list", null, MicronautRedisHeaders.TIMEOUT, 1));
                producer.sendBody("micronaut-redis:publish?channels=orders", "order-1");
                assertEquals("order-1", received.poll(10, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void consumersStartOnceTheServerIsUpWithTheSupervisingRouteController() throws Exception {
        try (RedisContainer redis = new RedisContainer()) {
            redis.start();
            int port;
            try (ServerSocket free = new ServerSocket(0)) {
                port = free.getLocalPort();
            }
            Map<String, Object> down = Map.of("redis.uri", "redis://localhost:" + port, "spec.name", "MicronautRedisServersTest");
            assertThrows(Exception.class, () -> ApplicationContext.run(down).close());

            Map<String, Object> supervised = new HashMap<>(down);
            supervised.put("camel.routecontroller.enabled", true);
            supervised.put("camel.routecontroller.back-off-delay", 100);
            try (ApplicationContext context = ApplicationContext.run(supervised)) {
                CamelContext camelContext = context.getBean(CamelContext.class);
                assertFalse(camelContext.getRouteController().getRouteStatus("supervised").isStarted());
                try (ServerSocket forwarder = new ServerSocket(port, 50, InetAddress.getLoopbackAddress())) {
                    Thread.ofPlatform().daemon().start(() -> forward(forwarder, redis));
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                    while (!camelContext.getRouteController().getRouteStatus("supervised").isStarted() && System.nanoTime() < deadline) {
                        Thread.sleep(50);
                    }
                    assertTrue(camelContext.getRouteController().getRouteStatus("supervised").isStarted());
                    assertEquals("1", redis.cli("PUBLISH", "orders", "order-1"));
                }
            }
        }
    }

    @Test
    void aConsumerThatCannotStartLeavesNoThreadPool() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of("redis.uri", "redis://localhost:1"))) {
            CamelContext camelContext = context.getBean(CamelContext.class);
            AtomicInteger pools = new AtomicInteger();
            AtomicInteger created = new AtomicInteger();
            camelContext.addLifecycleStrategy(new LifecycleStrategySupport() {
                @Override
                public void onThreadPoolAdd(CamelContext c, ThreadPoolExecutor pool, String id, String source, String route, String profile) {
                    created.incrementAndGet();
                    pools.incrementAndGet();
                }

                @Override
                public void onThreadPoolRemove(CamelContext c, ThreadPoolExecutor pool) {
                    pools.decrementAndGet();
                }
            });
            Consumer consumer = camelContext.getEndpoint("micronaut-redis:subscribe?channels=orders").createConsumer(exchange -> { });

            assertThrows(RuntimeException.class, consumer::start);

            assertEquals(1, created.get());
            assertEquals(0, pools.get());
        }
    }

    private static void forward(ServerSocket forwarder, RedisContainer redis) {
        try {
            while (true) {
                Socket client = forwarder.accept();
                Socket upstream = new Socket(redis.getHost(), redis.getMappedPort(6379));
                Thread.ofPlatform().daemon().start(() -> copy(client, upstream));
                Thread.ofPlatform().daemon().start(() -> copy(upstream, client));
            }
        } catch (IOException e) {
            // the test is over
        }
    }

    private static void copy(Socket from, Socket to) {
        try (from; to) {
            from.getInputStream().transferTo(to.getOutputStream());
        } catch (IOException e) {
            // one side is closed
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautRedisServersTest")
    static class SupervisedRoutes extends RouteBuilder {

        @Override
        public void configure() {
            from("micronaut-redis:subscribe?channels=orders").routeId("supervised").to("mock:orders");
        }
    }

    @Test
    void producersConnectOnlyWhenTheyAreUsed() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("redis.uri", "redis://localhost:1"))) {
            CamelContext camelContext = context.getBean(CamelContext.class);
            assertTrue(camelContext.isStarted());
            ProducerTemplate producer = camelContext.createProducerTemplate();
            assertThrows(CamelExecutionException.class, () -> producer.sendBody("micronaut-redis:set?key=k", "v"));
        }
        try (ApplicationContext context = ApplicationContext.run()) {
            ProducerTemplate producer = context.getBean(CamelContext.class).createProducerTemplate();
            CamelExecutionException failure = assertThrows(CamelExecutionException.class,
                () -> producer.sendBody("micronaut-redis:set?key=k", "v"));
            assertTrue(failure.getCause().getMessage().contains("configure redis.uri or redis.uris"));
        }
    }
}
