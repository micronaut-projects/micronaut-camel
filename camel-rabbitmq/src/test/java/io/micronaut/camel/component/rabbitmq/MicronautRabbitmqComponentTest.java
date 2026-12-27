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
package io.micronaut.camel.component.rabbitmq;

import com.rabbitmq.client.AMQP.BasicProperties;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.messaging.annotation.MessageHeader;
import io.micronaut.rabbitmq.annotation.Binding;
import io.micronaut.rabbitmq.annotation.Queue;
import io.micronaut.rabbitmq.annotation.RabbitClient;
import io.micronaut.rabbitmq.annotation.RabbitListener;
import io.micronaut.rabbitmq.annotation.RabbitProperty;
import io.micronaut.rabbitmq.connect.ChannelInitializer;
import io.micronaut.rabbitmq.connect.ChannelPool;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelExchangeException;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangeTimedOutException;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Property(name = "spec.name", value = "MicronautRabbitmqComponentTest")
@Property(name = "camel.component.micronaut-rabbitmq.auto-declare", value = "true")
class MicronautRabbitmqComponentTest implements TestPropertyProvider {

    private static final String SCHEME = "micronaut-rabbitmq:";

    private final RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:3.13-management");

    @Inject
    ApplicationContext applicationContext;

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Inject
    MicronautClient micronautClient;

    @Inject
    MicronautListener micronautListener;

    @Override
    public @NonNull Map<String, String> getProperties() {
        rabbit.start();
        try {
            rabbit.execInContainer("rabbitmqctl", "add_vhost", "second");
            rabbit.execInContainer("rabbitmqctl", "set_permissions", "-p", "second", rabbit.getAdminUsername(), ".*", ".*", ".*");
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return Map.of(
            "rabbitmq.servers.default.host", rabbit.getHost(),
            "rabbitmq.servers.default.port", String.valueOf(rabbit.getAmqpPort()),
            "rabbitmq.servers.default.username", rabbit.getAdminUsername(),
            "rabbitmq.servers.default.password", rabbit.getAdminPassword(),
            "rabbitmq.servers.second.host", rabbit.getHost(),
            "rabbitmq.servers.second.port", String.valueOf(rabbit.getAmqpPort()),
            "rabbitmq.servers.second.username", rabbit.getAdminUsername(),
            "rabbitmq.servers.second.password", rabbit.getAdminPassword(),
            "rabbitmq.servers.second.virtual-host", "second"
        );
    }

    @AfterEach
    void removeRoutes() throws Exception {
        MockEndpoint.resetMocks(camelContext);
        camelContext.getRouteController().removeAllRoutes();
    }

    @AfterAll
    void stopRabbit() {
        if (applicationContext != null) {
            applicationContext.stop();
        }
        rabbit.stop();
    }

    @Test
    void aRouteReceivesWhatARouteSends() throws Exception {
        consume("orders?queues=orders&routingKey=order", "mock:orders");
        MockEndpoint orders = mock("mock:orders");
        orders.expectedBodiesReceived("order-1");
        orders.expectedHeaderReceived(MicronautRabbitmqHeaders.EXCHANGE_NAME, "orders");
        orders.expectedHeaderReceived(MicronautRabbitmqHeaders.ROUTING_KEY, "order");
        orders.expectedHeaderReceived(MicronautRabbitmqHeaders.DELIVERY_MODE, 2);
        orders.expectedHeaderReceived(MicronautRabbitmqHeaders.REDELIVERED, false);

        producerTemplate.sendBody(SCHEME + "orders?routingKey=order", "order-1");

        orders.assertIsSatisfied();
    }

    @Test
    void aRouteReceivesWhatAMicronautClientSends() throws Exception {
        consume("default?queues=from-micronaut", "mock:from-micronaut");
        MockEndpoint received = mock("mock:from-micronaut");
        received.expectedMessageCount(1);

        micronautClient.send("order-1", "gold");

        received.assertIsSatisfied();
        assertEquals("order-1", received.getExchanges().get(0).getMessage().getBody(String.class));
        assertEquals("gold", received.getExchanges().get(0).getMessage().getHeader("tier"));
    }

    @Test
    void aMicronautListenerReceivesWhatARouteSends() throws Exception {
        producerTemplate.sendBodyAndHeaders(SCHEME + "default?routingKey=to-micronaut", "order-1",
            Map.of(MicronautRabbitmqHeaders.CONTENT_TYPE, "text/plain"));

        assertEquals("order-1", micronautListener.received.poll(10, TimeUnit.SECONDS));
    }

    @Test
    void aRouteRepliesToAMicronautClient() throws Exception {
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "default?queues=rpc-to-camel").setBody(simple("${body} shipped"));
            }
        });

        assertEquals("order-1 shipped", micronautClient.request("order-1"));
    }

    @Test
    void aRouteRequestsAReplyOfAMicronautListener() {
        assertEquals("ORDER-1", producerTemplate.requestBodyAndHeader(SCHEME + "default?routingKey=rpc-to-micronaut", "order-1",
            MicronautRabbitmqHeaders.CONTENT_TYPE, "text/plain", String.class));
    }

    @Test
    void aReplyHasThePropertiesOfTheReplyOnly() throws Exception {
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "default?queues=replies")
                    .setHeader(MicronautRabbitmqHeaders.TYPE, constant("reply"))
                    .setBody(constant("done"));
            }
        });

        Exchange reply = producerTemplate.request(SCHEME + "default?routingKey=replies", exchange -> {
            exchange.getMessage().setBody("work");
            exchange.getMessage().setHeaders(new HashMap<>(Map.of(
                MicronautRabbitmqHeaders.CORRELATION_ID, "request-1",
                MicronautRabbitmqHeaders.TYPE, "request",
                MicronautRabbitmqHeaders.MESSAGE_ID, "message-1",
                MicronautRabbitmqHeaders.PRIORITY, 3)));
        });

        assertNull(reply.getException());
        assertEquals("done", reply.getMessage().getBody(String.class));
        assertEquals("reply", reply.getMessage().getHeader(MicronautRabbitmqHeaders.TYPE));
        assertEquals("request-1", reply.getMessage().getHeader(MicronautRabbitmqHeaders.CORRELATION_ID));
        assertNull(reply.getMessage().getHeader(MicronautRabbitmqHeaders.MESSAGE_ID));
        assertNull(reply.getMessage().getHeader(MicronautRabbitmqHeaders.PRIORITY));
    }

    @Test
    void aRequestWithoutAReplyTimesOut() throws Exception {
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "default?queues=silent&disableReplyTo=true").to("mock:silent");
            }
        });
        mock("mock:silent").expectedMessageCount(1);

        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.requestBody(SCHEME + "default?routingKey=silent&replyTimeout=500ms", "anyone?"));

        assertInstanceOf(ExchangeTimedOutException.class, e.getCause());
        mock("mock:silent").assertIsSatisfied();
    }

    @Test
    void aRequestThatReachesNoQueueFailsAtOnce() {
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.requestBody(SCHEME + "default?routingKey=no-such-queue&replyTimeout=1m", "anyone?"));

        assertInstanceOf(CamelExchangeException.class, e.getCause());
        assertTrue(e.getCause().getMessage().contains("reaches no queue"), e.getCause().getMessage());
    }

    @Test
    void aMandatoryMessageThatReachesNoQueueFails() {
        producerTemplate.sendBody(SCHEME + "unbound", "lost");

        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody(SCHEME + "unbound?mandatory=true", "lost"));

        assertTrue(e.getCause().getMessage().contains("reaches no queue"), e.getCause().getMessage());
        // the pool still has channels to send with
        producerTemplate.sendBody(SCHEME + "unbound", "lost");
    }

    @Test
    void aMessageThatTheBrokerRefusesFails() throws Exception {
        String endpoint = SCHEME + "default?routingKey=full&queues=full&arg.queue.x-max-length=1&arg.queue.x-overflow=reject-publish";
        producerTemplate.sendBody(endpoint, "1");

        CamelExecutionException e = assertThrows(CamelExecutionException.class, () -> producerTemplate.sendBody(endpoint, "2"));

        assertTrue(e.getCause().getMessage().contains("the broker refused it"), e.getCause().getMessage());
        assertEquals("1", get("full"));
        assertNull(get("full"));
    }

    @Test
    void aRequestThatTheBrokerRefusesFailsAtOnce() throws Exception {
        String endpoint = SCHEME + "default?routingKey=busy&queues=busy&arg.queue.x-max-length=1&arg.queue.x-overflow=reject-publish";
        producerTemplate.sendBody(endpoint, "1");

        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.requestBody(endpoint + "&replyTimeout=1m", "2"));

        assertInstanceOf(CamelExchangeException.class, e.getCause());
        assertTrue(e.getCause().getMessage().contains("the broker refused it"), e.getCause().getMessage());
        assertEquals("1", get("busy"));
    }

    @Test
    void aRequestThatOneOfItsQueuesRefusesFails() throws Exception {
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "shared?queues=answering&routingKey=s").setBody(constant("answer"));
            }
        });
        String endpoint = SCHEME + "shared?routingKey=s&queues=refusing&arg.queue.x-max-length=1&arg.queue.x-overflow=reject-publish";
        producerTemplate.sendBody(endpoint, "1");

        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.requestBody(endpoint + "&replyTimeout=1m", "2"));

        assertTrue(e.getCause().getMessage().contains("the broker refused it"), e.getCause().getMessage());
        assertEquals("answer", producerTemplate.requestBody(endpoint + "&confirm=false", "3", String.class));
    }

    @Test
    void theDefaultExchangeNeedsARoutingKey() {
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody(SCHEME + "default", "order-1"));

        assertTrue(e.getCause().getMessage().contains("needs a routing key"), e.getCause().getMessage());
    }

    @Test
    void aMessageToAMissingExchangeFails() {
        CamelExecutionException e = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.sendBody(SCHEME + "no-such-exchange?autoDeclare=false", "lost"));

        assertTrue(e.getCause().getMessage().contains("the channel was closed"), e.getCause().getMessage());
    }

    @Test
    void aConsumerOfAMissingQueueDoesNotStart() {
        assertThrows(Exception.class, () -> consume("default?queues=no-such-queue&autoDeclare=false", "mock:none"));
    }

    @Test
    void aProducerDeclaresItsQueueAgainWhenItIsGone() throws Exception {
        String endpoint = SCHEME + "requeued?queues=requeued&routingKey=r";
        producerTemplate.sendBody(endpoint, "1");
        onChannel("default", channel -> channel.queueDelete("requeued"));

        producerTemplate.sendBody(endpoint, "2");

        assertEquals("2", get("requeued"));
        assertNull(get("requeued"));
    }

    @Test
    void aProducerDeclaresItsExchangeAgainWhenItIsGone() throws Exception {
        String endpoint = SCHEME + "redeclared?queues=redeclared&routingKey=r";
        producerTemplate.sendBody(endpoint, "1");
        onChannel("default", channel -> channel.exchangeDelete("redeclared"));

        producerTemplate.sendBody(endpoint, "2");

        assertEquals("1", get("redeclared"));
        assertEquals("2", get("redeclared"));
        assertNull(get("redeclared"));
    }

    @Test
    void aMessageFailsWhenItsQueueIsDeclaredOtherwiseMeanwhile() throws Exception {
        String endpoint = SCHEME + "default?queues=changed&routingKey=changed";
        producerTemplate.sendBody(endpoint, "1");
        onChannel("default", channel -> {
            channel.queueDelete("changed");
            channel.queueDeclare("changed", false, false, false, Map.of());
        });

        assertThrows(CamelExecutionException.class, () -> producerTemplate.sendBody(endpoint, "2"));

        onChannel("default", channel -> channel.queueDelete("changed"));
        producerTemplate.sendBody(endpoint, "3");
        assertEquals("3", get("changed"));
    }

    @Test
    void headersOverrideTheExchangeAndTheRoutingKey() throws Exception {
        onChannel("default", channel -> channel.queueDeclare("overridden", false, false, true, Map.of()));

        Exchange sent = producerTemplate.send(SCHEME + "unbound", exchange -> {
            exchange.getMessage().setBody("order-1");
            exchange.getMessage().setHeader(MicronautRabbitmqHeaders.EXCHANGE_OVERRIDE_NAME, "");
            exchange.getMessage().setHeader(MicronautRabbitmqHeaders.ROUTING_OVERRIDE_KEY, "overridden");
        });

        assertNull(sent.getException());
        // they are for this endpoint only
        assertFalse(sent.getMessage().getHeaders().containsKey(MicronautRabbitmqHeaders.EXCHANGE_OVERRIDE_NAME));
        assertFalse(sent.getMessage().getHeaders().containsKey(MicronautRabbitmqHeaders.ROUTING_OVERRIDE_KEY));
        assertEquals("order-1", get("overridden"));
    }

    @Test
    void headersAreConvertedAndFiltered() throws Exception {
        onChannel("default", channel -> channel.queueDeclare("headers", false, false, true, Map.of()));
        UUID id = UUID.randomUUID();

        producerTemplate.send(SCHEME + "default?routingKey=headers&persistent=false", exchange -> {
            exchange.getMessage().setBody("order-1");
            exchange.getMessage().setHeader("text", "a");
            exchange.getMessage().setHeader("number", 7L);
            exchange.getMessage().setHeader("id", id);
            exchange.getMessage().setHeader("price", new BigDecimal("12.50"));
            exchange.getMessage().setHeader("huge", new BigDecimal("12345678901234567890.5"));
            exchange.getMessage().setHeader("list", List.of("a", id));
            exchange.getMessage().setHeader("map", Map.of("id", id, "object", new Object()));
            exchange.getMessage().setHeader("object", new Object());
            exchange.getMessage().setHeader("CamelInternal", "secret");
            exchange.getMessage().setHeader(Exchange.CONTENT_TYPE, "application/json");
            exchange.getMessage().setHeader(MicronautRabbitmqHeaders.TIMESTAMP, new Date(5000));
            exchange.getMessage().setHeader(MicronautRabbitmqHeaders.EXPIRATION, 60000);
        });

        BasicProperties[] properties = new BasicProperties[1];
        onChannel("default", channel -> {
            GetResponse response = channel.basicGet("headers", true);
            properties[0] = response.getProps();
        });
        Map<String, Object> headers = properties[0].getHeaders();
        assertEquals("a", headers.get("text").toString());
        assertEquals(7L, headers.get("number"));
        assertEquals(id.toString(), headers.get("id").toString());
        assertEquals(new BigDecimal("12.50"), headers.get("price"));
        assertEquals("12345678901234567890.5", headers.get("huge").toString());
        assertEquals(2, ((List<?>) headers.get("list")).size());
        assertEquals(Map.of("id", id.toString()).toString(), headers.get("map").toString());
        assertFalse(headers.containsKey("object"));
        assertTrue(headers.keySet().stream().noneMatch(name -> name.toLowerCase().startsWith("camel")), headers.toString());
        assertEquals("application/json", properties[0].getContentType());
        assertEquals(new Date(5000), properties[0].getTimestamp());
        assertEquals("60000", properties[0].getExpiration());
        assertEquals(1, properties[0].getDeliveryMode());
    }

    @Test
    void aMessageCannotSetCamelHeaders() throws Exception {
        consume("default?queues=untrusted", "mock:untrusted");
        MockEndpoint untrusted = mock("mock:untrusted");
        untrusted.expectedMessageCount(1);

        onChannel("default", channel -> channel.basicPublish("", "untrusted", new BasicProperties.Builder()
            .headers(Map.of("CamelHttpUri", "http://localhost", "CAMELFileName", "x", "tier", "gold", "nested", Map.of("a", List.of("b")))).build(),
            "order-1".getBytes(StandardCharsets.UTF_8)));

        untrusted.assertIsSatisfied();
        Map<String, Object> headers = untrusted.getExchanges().get(0).getMessage().getHeaders();
        assertFalse(headers.containsKey("CamelHttpUri"));
        assertFalse(headers.containsKey("CAMELFileName"));
        assertEquals("gold", headers.get("tier"));
        assertEquals(Map.of("a", List.of("b")), headers.get("nested"));
    }

    @Test
    void aFailedMessageGoesToTheDeadLetterExchange() throws Exception {
        onChannel("default", channel -> channel.queueDeclare("dead", false, false, true, Map.of()));
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "default?queues=failing&arg.queue.x-dead-letter-exchange=&arg.queue.x-dead-letter-routing-key=dead"
                    + "&arg.queue.x-message-ttl=60000&arg.queue.x-single-active-consumer=true&arg.consumer.x-priority=5")
                    .throwException(new IllegalStateException("Forced failure"));
            }
        });

        producerTemplate.sendBody(SCHEME + "default?routingKey=failing", "order-1");

        assertEquals("order-1", awaitGet("dead"));
        assertNull(get("failing"));
    }

    @Test
    void aFailedMessageIsProcessedAgainWithRequeue() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        List<Boolean> redelivered = new CopyOnWriteArrayList<>();
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "default?queues=requeued&requeue=true")
                    .process(exchange -> {
                        redelivered.add(exchange.getExchangeExtension().isExternalRedelivered(exchange.getMessage()));
                        if (attempts.incrementAndGet() == 1) {
                            throw new IllegalStateException("Forced failure");
                        }
                    })
                    .choice()
                        .when(exchange -> attempts.get() == 2).markRollbackOnly().endChoice()
                        .otherwise().to("mock:requeued");
            }
        });
        MockEndpoint requeued = mock("mock:requeued");
        requeued.expectedBodiesReceived("order-1");
        requeued.expectedHeaderReceived(MicronautRabbitmqHeaders.REDELIVERED, true);

        producerTemplate.sendBody(SCHEME + "default?routingKey=requeued", "order-1");

        requeued.assertIsSatisfied();
        assertEquals(3, attempts.get());
        assertEquals(List.of(false, true, true), redelivered);
    }

    @Test
    void anErrorOfTheRouteRejectsTheMessage() throws Exception {
        onChannel("default", channel -> channel.queueDeclare("dead-errors", false, false, true, Map.of()));
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "default?queues=errors&arg.queue.x-dead-letter-exchange=&arg.queue.x-dead-letter-routing-key=dead-errors")
                    .routeId("errors")
                    .process(exchange -> {
                        throw new AssertionError("Forced error");
                    });
            }
        });

        producerTemplate.sendBody(SCHEME + "default?routingKey=errors", "order-1");

        assertEquals("order-1", awaitGet("dead-errors"));
        // Camel keeps an exchange that ends with an error in flight, so the route does not stop gracefully
        camelContext.getRouteController().stopRoute("errors", 1, TimeUnit.SECONDS);
    }

    @Test
    void aFailedMessageIsGoneWithoutAcknowledgement() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        CountDownLatch failed = new CountDownLatch(1);
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "default?queues=unacknowledged&acknowledgeMode=none&requeue=true").routeId("unacknowledged")
                    .process(exchange -> {
                        attempts.incrementAndGet();
                        failed.countDown();
                        throw new IllegalStateException("Forced failure");
                    });
            }
        });

        producerTemplate.sendBody(SCHEME + "default?routingKey=unacknowledged", "order-1");

        assertTrue(failed.await(10, TimeUnit.SECONDS));
        camelContext.getRouteController().stopRoute("unacknowledged");
        assertNull(get("unacknowledged"));
        assertEquals(1, attempts.get());
    }

    @Test
    void aSuspendedRouteLeavesTheMessagesInTheQueue() throws Exception {
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "default?queues=suspended").routeId("suspended").to("mock:suspended");
            }
        });
        camelContext.getRouteController().suspendRoute("suspended");
        MockEndpoint suspended = mock("mock:suspended");
        suspended.expectedMessageCount(0);
        suspended.setAssertPeriod(500);

        producerTemplate.sendBody(SCHEME + "default?routingKey=suspended", "order-1");

        suspended.assertIsSatisfied();
        suspended.reset();
        suspended.expectedBodiesReceived("order-1");
        camelContext.getRouteController().resumeRoute("suspended");
        suspended.assertIsSatisfied();
    }

    @Test
    void theMessageInProgressIsAcknowledgedWhenTheRouteStops() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> processed = new CopyOnWriteArrayList<>();
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "default?queues=in-progress").routeId("in-progress")
                    .process(exchange -> {
                        entered.countDown();
                        release.await(20, TimeUnit.SECONDS);
                        processed.add(exchange.getMessage().getBody(String.class));
                    });
            }
        });
        producerTemplate.sendBody(SCHEME + "default?routingKey=in-progress", "order-1");
        producerTemplate.sendBody(SCHEME + "default?routingKey=in-progress", "order-2");
        assertTrue(entered.await(10, TimeUnit.SECONDS));

        CompletableFuture<Void> stopped = CompletableFuture.runAsync(() -> {
            try {
                camelContext.getRouteController().stopRoute("in-progress", 20, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        // the subscription ends before the message is processed
        awaitConsumers("in-progress", 0);
        assertFalse(stopped.isDone());
        release.countDown();
        stopped.get(20, TimeUnit.SECONDS);

        // the first message is acknowledged, and the one that was prefetched is back in the queue
        assertEquals("order-2", awaitGet("in-progress"));
        assertNull(get("in-progress"));
        assertEquals(List.of("order-1"), processed);
    }

    @Test
    void messagesAreProcessedConcurrently() throws Exception {
        CountDownLatch together = new CountDownLatch(3);
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + "default?queues=concurrent&concurrentConsumers=3&prefetchCount=1")
                    .process(exchange -> {
                        together.countDown();
                        assertTrue(together.await(10, TimeUnit.SECONDS));
                    })
                    .to("mock:concurrent");
            }
        });
        MockEndpoint concurrent = mock("mock:concurrent");
        concurrent.expectedBodiesReceivedInAnyOrder("1", "2", "3");

        for (String body : List.of("1", "2", "3")) {
            producerTemplate.sendBody(SCHEME + "default?routingKey=concurrent&confirm=false", body);
        }

        concurrent.assertIsSatisfied();
    }

    @Test
    void severalQueuesAreBoundToAnExchange() throws Exception {
        consume("news?exchangeType=fanout&queues=news-1, news-2", "mock:news");
        MockEndpoint news = mock("mock:news");
        news.expectedBodiesReceived("hello", "hello");

        producerTemplate.sendBody(SCHEME + "news?exchangeType=fanout", "hello");

        news.assertIsSatisfied();
    }

    @Test
    void anEndpointUsesANamedConnection() throws Exception {
        producerTemplate.sendBody(SCHEME + "default?routingKey=second-only&queues=second-only&connection=second", "order-1");

        onChannel("second", channel -> assertEquals(1, channel.messageCount("second-only")));
        assertThrows(IOException.class, () -> onChannel("default", channel -> channel.queueDeclarePassive("second-only")));
        Exception e = assertThrows(Exception.class,
            () -> producerTemplate.sendBody(SCHEME + "default?routingKey=second-only&connection=third", "order-1"));
        assertTrue(rootCause(e).getMessage().contains("named 'third'"), rootCause(e).getMessage());
    }

    @Test
    void manyMessagesOfSeveralThreadsAreConfirmed() throws Exception {
        consume("default?queues=many&concurrentConsumers=2", "mock:many");
        MockEndpoint many = mock("mock:many");
        many.expectedMessageCount(200);

        CompletableFuture.allOf(IntStream.range(0, 4).mapToObj(thread -> CompletableFuture.runAsync(() -> {
            for (int i = 0; i < 50; i++) {
                producerTemplate.sendBody(SCHEME + "default?routingKey=many", thread + "-" + i);
            }
        })).toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);

        many.assertIsSatisfied();
        assertEquals(200, many.getExchanges().stream().map(exchange -> exchange.getMessage().getBody(String.class)).distinct().count());
    }

    private void consume(String endpoint, String to) throws Exception {
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from(SCHEME + endpoint).convertBodyTo(String.class).to(to);
            }
        });
    }

    private MockEndpoint mock(String uri) {
        return camelContext.getEndpoint(uri, MockEndpoint.class);
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private String awaitGet(String queue) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        String body = get(queue);
        while (body == null && System.nanoTime() < deadline) {
            Thread.sleep(50);
            body = get(queue);
        }
        return body;
    }

    private void awaitConsumers(String queue, int count) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        long[] consumers = {-1};
        while (consumers[0] != count) {
            assertTrue(System.nanoTime() < deadline, "The queue has " + consumers[0] + " consumers");
            onChannel("default", channel -> consumers[0] = channel.consumerCount(queue));
            Thread.sleep(20);
        }
    }

    private String get(String queue) throws Exception {
        String[] body = new String[1];
        onChannel("default", channel -> {
            GetResponse response = channel.basicGet(queue, true);
            body[0] = response == null ? null : new String(response.getBody(), StandardCharsets.UTF_8);
        });
        return body[0];
    }

    private void onChannel(String connection, ChannelCallback callback) throws IOException {
        ChannelPool channels = applicationContext.getBean(ChannelPool.class, Qualifiers.byName(connection));
        Channel channel = channels.getChannel();
        try {
            callback.accept(channel);
        } finally {
            channels.returnChannel(channel);
        }
        assertNotNull(channel);
    }

    @FunctionalInterface
    interface ChannelCallback {

        void accept(Channel channel) throws IOException;
    }

    @RabbitClient
    @Requires(property = "spec.name", value = "MicronautRabbitmqComponentTest")
    interface MicronautClient {

        @Binding("from-micronaut")
        @RabbitProperty(name = "contentType", value = "text/plain")
        void send(String body, @MessageHeader("tier") String tier);

        @Binding("rpc-to-camel")
        @RabbitProperty(name = "replyTo", value = "amq.rabbitmq.reply-to")
        @RabbitProperty(name = "contentType", value = "text/plain")
        String request(String body);
    }

    @RabbitListener
    @Requires(property = "spec.name", value = "MicronautRabbitmqComponentTest")
    static class MicronautListener {

        final BlockingQueue<String> received = new LinkedBlockingQueue<>();

        @Queue("to-micronaut")
        void receive(String body) {
            received.add(body);
        }

        @Queue("rpc-to-micronaut")
        @RabbitProperty(name = "contentType", value = "text/plain")
        String reply(String body) {
            return body.toUpperCase();
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautRabbitmqComponentTest")
    static class Queues extends ChannelInitializer {

        @Override
        public void initialize(Channel channel, String name) throws IOException {
            if ("default".equals(name)) {
                for (String queue : List.of("to-micronaut", "rpc-to-micronaut")) {
                    channel.queueDeclare(queue, false, false, false, Map.of());
                }
            }
        }
    }
}
