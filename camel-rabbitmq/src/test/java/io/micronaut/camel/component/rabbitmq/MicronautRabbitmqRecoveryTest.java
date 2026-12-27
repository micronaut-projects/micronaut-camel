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

import com.rabbitmq.client.Channel;
import io.micronaut.context.ApplicationContext;
import io.micronaut.rabbitmq.connect.ChannelPool;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.ExchangePattern;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.ServiceStatus;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The consumers of the {@code micronaut-rabbitmq} component consume again after they lose their channel.
 */
class MicronautRabbitmqRecoveryTest {

    private static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3.13-management");

    @BeforeAll
    static void startRabbit() {
        RABBIT.start();
    }

    @AfterAll
    static void stopRabbit() {
        RABBIT.stop();
    }

    @Test
    void aDeletedQueueIsDeclaredAndConsumedAgain() throws Exception {
        try (ApplicationContext context = run(RABBIT.getAmqpPort(), Map.of())) {
            addRoute(context, "deleted", "autoDeclare=true");
            assertReceived(context, "deleted", "before");

            onChannel(context, channel -> channel.queueDelete("deleted"));

            awaitConsumers(context, "deleted", 1);
            assertReceived(context, "deleted", "after");
        }
    }

    @Test
    void aQueueThatTheApplicationDeclaresIsConsumedOnceItIsBack() throws Exception {
        try (ApplicationContext context = run(RABBIT.getAmqpPort(), Map.of())) {
            onChannel(context, channel -> channel.queueDeclare("external", false, false, false, Map.of()));
            addRoute(context, "external", "autoDeclare=false");

            onChannel(context, channel -> channel.queueDelete("external"));
            // at least one attempt finds no queue
            Thread.sleep(1000);
            onChannel(context, channel -> channel.queueDeclare("external", false, false, false, Map.of()));

            awaitConsumers(context, "external", 1);
            assertReceived(context, "external", "after");
        }
    }

    @Test
    void aLostConnectionIsRecovered() throws Exception {
        try (ApplicationContext context = run(RABBIT.getAmqpPort(), Map.of())) {
            addRoute(context, "lost", "autoDeclare=true&concurrentConsumers=2");
            assertReceived(context, "lost", "before");

            closeAllConnections();

            // as many consumers as before: neither lost nor recovered twice
            awaitConsumers(context, "lost", 2);
            assertReceived(context, "lost", "after");
            Thread.sleep(1000);
            awaitConsumers(context, "lost", 2);
        }
    }

    @Test
    void aStoppedRouteIsNotRecovered() throws Exception {
        try (ApplicationContext context = run(RABBIT.getAmqpPort(), Map.of())) {
            addRoute(context, "stopped", "autoDeclare=true");
            context.getBean(CamelContext.class).getRouteController().stopRoute("stopped");

            closeAllConnections();

            Thread.sleep(1500);
            awaitConsumers(context, "stopped", 0);
        }
    }

    @Test
    void nothingIsRecoveredWhenTheTopologyRecoveryIsDisabled() throws Exception {
        try (ApplicationContext context = run(RABBIT.getAmqpPort(), Map.of("rabbitmq.topology-recovery-enabled", false))) {
            addRoute(context, "unrecovered", "autoDeclare=true");

            onChannel(context, channel -> channel.queueDelete("unrecovered"));
            Thread.sleep(1000);

            assertThrows(IOException.class, () -> onChannel(context, channel -> channel.queueDeclarePassive("unrecovered")));
        }
    }

    @Test
    void aRouteStartsWhileTheBrokerIsDown() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        // the forwarder listens on this machine, wherever the container runs
        String forwarderHost = InetAddress.getLoopbackAddress().getHostAddress();
        try (ApplicationContext context = run(port, Map.of("rabbitmq.host", forwarderHost))) {
            addRoute(context, "late", "autoDeclare=true");
            assertEquals(ServiceStatus.Started, context.getBean(CamelContext.class).getRouteController().getRouteStatus("late"));
            assertThrows(CamelExecutionException.class, () -> context.getBean(ProducerTemplate.class)
                .sendBody("micronaut-rabbitmq:default?routingKey=late", "too early"));

            try (Forwarder _ = new Forwarder(port, RABBIT.getHost(), RABBIT.getAmqpPort())) {
                awaitConsumers(context, "late", 1);
                assertReceived(context, "late", "after");
                context.getBean(CamelContext.class).stop();
            }
        }
    }

    @Test
    void aRouteReceivesTheReplyToItsRequestWithASingleConsumerThread() throws Exception {
        try (ApplicationContext context = run(RABBIT.getAmqpPort(), Map.of(
            "micronaut.executors.single.type", "fixed",
            "micronaut.executors.single.n-threads", 1,
            "rabbitmq.consumer-executor", "single"))) {
            context.getBean(CamelContext.class).addRoutes(new RouteBuilder() {
                @Override
                public void configure() {
                    from("micronaut-rabbitmq:default?queues=price&autoDeclare=true").setBody(simple("price of ${body}"));
                    from("micronaut-rabbitmq:default?queues=priced&autoDeclare=true")
                        .to(ExchangePattern.InOut, "micronaut-rabbitmq:default?routingKey=price&replyTimeout=5s")
                        .convertBodyTo(String.class).to("mock:priced");
                }
            });
            MockEndpoint mock = context.getBean(CamelContext.class).getEndpoint("mock:priced", MockEndpoint.class);
            // in order, as the messages of a subscription are still processed one at a time
            mock.expectedBodiesReceived("price of tea", "price of milk");
            ProducerTemplate producerTemplate = context.getBean(ProducerTemplate.class);

            producerTemplate.sendBody("micronaut-rabbitmq:default?routingKey=priced", "tea");
            producerTemplate.sendBody("micronaut-rabbitmq:default?routingKey=priced", "milk");

            mock.assertIsSatisfied();
        }
    }

    @Test
    void aProducerDoesNotWaitForABrokerThatDoesNotAnswer() throws Exception {
        try (ApplicationContext context = run(RABBIT.getAmqpPort(), Map.of())) {
            ProducerTemplate producerTemplate = context.getBean(ProducerTemplate.class);
            String endpoint = "micronaut-rabbitmq:amq.direct?confirmTimeout=300ms";
            producerTemplate.sendBody(endpoint, "before");
            RABBIT.getDockerClient().pauseContainerCmd(RABBIT.getContainerId()).exec();
            try {
                CamelExecutionException e = assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> assertThrows(CamelExecutionException.class, () -> producerTemplate.sendBody(endpoint, "late")));
                assertTrue(e.getCause().getMessage().contains("did not confirm"), e.getCause().getMessage());
            } finally {
                RABBIT.getDockerClient().unpauseContainerCmd(RABBIT.getContainerId()).exec();
            }
            producerTemplate.sendBody("micronaut-rabbitmq:amq.direct?confirmTimeout=10s", "after");
        }
    }

    private static void closeAllConnections() throws IOException, InterruptedException {
        Container.ExecResult result = RABBIT.execInContainer("rabbitmqctl", "close_all_connections", "test");
        assertEquals(0, result.getExitCode(), result::getStderr);
    }

    private static ApplicationContext run(int port, Map<String, Object> properties) {
        Map<String, Object> all = new HashMap<>(Map.of(
            "rabbitmq.host", RABBIT.getHost(),
            "rabbitmq.port", port,
            "rabbitmq.username", RABBIT.getAdminUsername(),
            "rabbitmq.password", RABBIT.getAdminPassword(),
            "rabbitmq.network-recovery-interval", 300));
        all.putAll(properties);
        return ApplicationContext.run(all);
    }

    private static void addRoute(ApplicationContext context, String queue, String options) throws Exception {
        context.getBean(CamelContext.class).addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from("micronaut-rabbitmq:default?queues=" + queue + "&" + options).routeId(queue)
                    .convertBodyTo(String.class).to("mock:" + queue);
            }
        });
    }

    private static void assertReceived(ApplicationContext context, String queue, String body) throws InterruptedException {
        MockEndpoint mock = context.getBean(CamelContext.class).getEndpoint("mock:" + queue, MockEndpoint.class);
        mock.reset();
        mock.expectedBodiesReceived(body);
        context.getBean(ProducerTemplate.class).sendBody("micronaut-rabbitmq:default?mandatory=true&routingKey=" + queue, body);
        mock.assertIsSatisfied();
    }

    private static void awaitConsumers(ApplicationContext context, String queue, long count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (true) {
            Object found;
            try {
                long[] consumers = new long[1];
                onChannel(context, channel -> consumers[0] = channel.consumerCount(queue));
                if (consumers[0] == count) {
                    return;
                }
                found = consumers[0];
            } catch (IOException | RuntimeException e) {
                // no queue or no connection yet
                found = e;
            }
            assertTrue(System.nanoTime() < deadline, "The consumers of the queue: " + found);
            Thread.sleep(50);
        }
    }

    private static void onChannel(ApplicationContext context, ChannelCallback callback) throws IOException {
        ChannelPool channels = context.getBean(ChannelPool.class);
        Channel channel = channels.getChannel();
        try {
            callback.accept(channel);
        } finally {
            channels.returnChannel(channel);
        }
    }

    @FunctionalInterface
    interface ChannelCallback {

        void accept(Channel channel) throws IOException;
    }

    /**
     * A broker that comes up at a port that is known before.
     */
    private static final class Forwarder implements Closeable {

        private final ServerSocket server;
        private final List<Socket> sockets = new CopyOnWriteArrayList<>();

        Forwarder(int port, String targetHost, int targetPort) throws IOException {
            server = new ServerSocket(port, 50, InetAddress.getLoopbackAddress());
            Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket client = server.accept();
                        Socket target = new Socket(targetHost, targetPort);
                        sockets.add(client);
                        sockets.add(target);
                        copy(client, target);
                        copy(target, client);
                    } catch (IOException _) {
                        // closed
                    }
                }
            });
        }

        private static void copy(Socket from, Socket to) {
            Thread.ofVirtual().start(() -> {
                try (from; to; InputStream in = from.getInputStream(); OutputStream out = to.getOutputStream()) {
                    in.transferTo(out);
                } catch (IOException _) {
                    // closed
                }
            });
        }

        @Override
        public void close() throws IOException {
            server.close();
            for (Socket socket : sockets) {
                socket.close();
            }
        }
    }
}
