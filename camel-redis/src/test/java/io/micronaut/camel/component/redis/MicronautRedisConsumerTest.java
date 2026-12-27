package io.micronaut.camel.component.redis;

import io.lettuce.core.api.StatefulRedisConnection;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "MicronautRedisConsumerTest")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MicronautRedisConsumerTest implements TestPropertyProvider {

    static final RedisContainer REDIS = new RedisContainer();

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producer;

    @Inject
    StatefulRedisConnection<String, String> redis;

    @Inject
    Routes routes;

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
    void reset() {
        routes.received.clear();
    }

    @Test
    void messagesOfTheApplicationAreConsumed() throws Exception {
        redis.sync().publish("orders", "order-1");
        redis.sync().publish("returns", "return-1");

        assertReceived("orders", null, "order-1");
        assertReceived("returns", null, "return-1");
    }

    @Test
    void patternsAreMatched() throws Exception {
        redis.sync().publish("stock.books", "12");

        assertReceived("stock.books", "stock.*", "12");
    }

    @Test
    void producersPublishToTheChannelsOfTheEndpoint() throws Exception {
        Object body = producer.requestBodyAndHeader("micronaut-redis:publish?channels=orders,returns", "both",
            MicronautRedisHeaders.CHANNEL, "ignored");

        assertEquals("both", body);
        assertReceived("orders", null, "both");
        assertReceived("returns", null, "both");
    }

    @Test
    void aStreamIsPublishedToEveryChannel() throws Exception {
        producer.sendBody("micronaut-redis:publish?channels=orders,returns",
            new ByteArrayInputStream("streamed".getBytes(StandardCharsets.UTF_8)));

        assertReceived("orders", null, "streamed");
        assertReceived("returns", null, "streamed");
    }

    @Test
    void producersPublishToTheChannelOfTheMessage() throws Exception {
        producer.sendBodyAndHeaders("micronaut-redis:publish", "the body",
            Map.of(MicronautRedisHeaders.CHANNEL, "orders", MicronautRedisHeaders.MESSAGE, "the header"));

        assertReceived("orders", null, "the header");
    }

    @Test
    void bytesAreConsumed() throws Exception {
        byte[] bytes = {0, (byte) 0xff, 1};
        producer.sendBody("micronaut-redis:publish?channels=bytes", bytes);

        assertArrayEquals(bytes, (byte[]) take().getIn().getBody());
    }

    @Test
    void messagesAreProcessedInOrderAndRoutesCanUseRedis() throws Exception {
        for (int i = 0; i < 200; i++) {
            redis.async().publish("counted", String.valueOf(i));
        }

        List<String> bodies = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            bodies.add(take().getIn().getBody(String.class));
        }
        // the body is the number of messages after each, from a command on the same client
        assertEquals(IntStream.range(0, 200).mapToObj(i -> i + "=" + (i + 1)).toList(), bodies);
    }

    @Test
    void aFailedMessageDoesNotStopTheConsumer() throws Exception {
        redis.sync().publish("orders", "fail");
        redis.sync().publish("orders", "order-2");

        assertReceived("orders", null, "order-2");
    }

    @Test
    void messagesBeyondTheQueueAreDropped() throws Exception {
        redis.sync().publish("slow", "0");
        assertTrue(routes.busy.await(10, TimeUnit.SECONDS));
        for (int i = 1; i <= 5; i++) {
            redis.sync().publish("slow", String.valueOf(i));
        }
        // the messages come on another connection than the replies: the route is busy with the first, the queue takes two,
        // and the consumer drops the last three once it has received them
        MicronautRedisConsumer consumer = (MicronautRedisConsumer) camelContext.getRoute("slow").getConsumer();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (consumer.droppedMessages() < 3 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(3, consumer.droppedMessages());
        routes.release.countDown();

        assertReceived("slow", null, "0");
        assertReceived("slow", null, "1");
        assertReceived("slow", null, "2");
        assertNull(routes.received.poll(500, TimeUnit.MILLISECONDS));
    }

    @Test
    void aSuspendedRouteDoesNotSubscribe() throws Exception {
        camelContext.getRouteController().suspendRoute("orders");
        awaitNoSubscriber("orders");
        assertEquals(0, redis.sync().publish("orders", "missed"));

        camelContext.getRouteController().resumeRoute("orders");
        assertEquals(1, redis.sync().publish("orders", "resumed"));
        assertReceived("orders", null, "resumed");

        camelContext.getRouteController().stopRoute("orders");
        awaitNoSubscriber("orders");
        assertEquals(0, redis.sync().publish("orders", "missed"));
        camelContext.getRouteController().startRoute("orders");
        assertEquals(1, redis.sync().publish("orders", "restarted"));
        assertReceived("orders", null, "restarted");
    }

    @Test
    void stoppingARouteProcessesTheMessagesThatWait() throws Exception {
        for (int i = 0; i < 5; i++) {
            redis.sync().publish("steady", String.valueOf(i));
        }
        assertReceived("steady", null, "0");
        camelContext.getRouteController().stopRoute("steady");

        for (int i = 1; i < 5; i++) {
            assertReceived("steady", null, String.valueOf(i));
        }
    }

    @Test
    void aLostConnectionIsRestored() throws Exception {
        List<String> before = subscribers();
        assertEquals(before.size(), Integer.parseInt(REDIS.cli("CLIENT", "KILL", "TYPE", "pubsub")));

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while ((subscribers().size() < before.size() || redis.sync().pubsubNumsub("orders").get("orders") == 0)
            && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        // the connections are new ones
        assertTrue(Collections.disjoint(before, subscribers()));
        redis.sync().publish("orders", "after");
        assertReceived("orders", null, "after");
    }

    @Test
    void theConcurrencyIsLimited() throws Exception {
        for (int i = 0; i < 30; i++) {
            redis.sync().publish("concurrent", String.valueOf(i));
        }
        for (int i = 0; i < 30; i++) {
            take();
        }

        assertEquals(3, routes.highest.get());
    }

    /**
     * Waits until Redis has noticed that the connection of the consumer is closed.
     */
    private void awaitNoSubscriber(String channel) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (redis.sync().pubsubNumsub(channel).get(channel) > 0 && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
    }

    /**
     * @return The ids of the connections that are subscribed
     */
    private List<String> subscribers() throws Exception {
        return REDIS.cli("CLIENT", "LIST", "TYPE", "pubsub").lines().map(client -> client.split(" ")[0]).toList();
    }

    private Exchange take() throws InterruptedException {
        Exchange exchange = routes.received.poll(10, TimeUnit.SECONDS);
        assertNotNull(exchange, "a message");
        return exchange;
    }

    private void assertReceived(String channel, String pattern, String body) throws InterruptedException {
        Exchange exchange = take();
        assertEquals(channel, exchange.getIn().getHeader(MicronautRedisHeaders.CHANNEL));
        assertEquals(pattern, exchange.getIn().getHeader(MicronautRedisHeaders.PATTERN));
        assertEquals(body, exchange.getIn().getBody());
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautRedisConsumerTest")
    static class Routes extends RouteBuilder {

        final BlockingQueue<Exchange> received = new LinkedBlockingQueue<>();
        final CountDownLatch busy = new CountDownLatch(1);
        final AtomicInteger running = new AtomicInteger();
        final AtomicInteger highest = new AtomicInteger();
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void configure() {
            from("micronaut-redis:subscribe?channels=orders, returns").routeId("orders")
                .filter(body().isEqualTo("fail")).throwException(new IllegalStateException("expected by the test")).end()
                .process(this::receive);

            from("micronaut-redis:psubscribe?channels=stock.*").process(this::receive);

            from("micronaut-redis:subscribe?channels=bytes&binary=true").process(this::receive);

            from("micronaut-redis:subscribe?channels=counted")
                .setProperty("message", body())
                .to("micronaut-redis:incr?key=counter")
                .setBody(simple("${exchangeProperty.message}=${body}"))
                .process(this::receive);

            from("micronaut-redis:subscribe?channels=slow&queueSize=2").routeId("slow")
                .process(exchange -> {
                    busy.countDown();
                    release.await(20, TimeUnit.SECONDS);
                })
                .process(this::receive);

            from("micronaut-redis:subscribe?channels=concurrent&concurrentConsumers=3")
                .process(exchange -> highest.accumulateAndGet(running.incrementAndGet(), Math::max))
                .delay(20)
                .process(exchange -> running.decrementAndGet())
                .process(this::receive);

            from("micronaut-redis:subscribe?channels=steady").routeId("steady")
                .delay(100)
                .process(this::receive);
        }

        private void receive(Exchange exchange) {
            received.add(exchange.copy());
        }
    }
}
