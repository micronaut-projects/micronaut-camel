package io.micronaut.camel.component.rabbitmq;

import com.rabbitmq.client.Channel;
import io.micronaut.context.ApplicationContext;
import io.micronaut.rabbitmq.connect.ChannelPool;
import org.apache.camel.CamelContext;
import org.apache.camel.ExchangePattern;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.junit.jupiter.api.Test;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * A route waits for the replies to its requests on the connection that it consumes from, whose only
 * consumer thread receives them.
 */
class MicronautRabbitmqSingleThreadTest {

    @Test
    void aRouteReceivesTheRepliesToItsRequests() throws Exception {
        // more than the RabbitMQ client keeps for a channel, 1000
        List<String> products = IntStream.range(0, 1200).mapToObj(i -> "product " + i).toList();
        try (RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:3.13-management")) {
            rabbit.start();
            try (ApplicationContext context = ApplicationContext.run(Map.of(
                "rabbitmq.host", rabbit.getHost(),
                "rabbitmq.port", rabbit.getAmqpPort(),
                "rabbitmq.username", rabbit.getAdminUsername(),
                "rabbitmq.password", rabbit.getAdminPassword(),
                "rabbitmq.consumer-executor", "single",
                "micronaut.executors.single.type", "fixed",
                "micronaut.executors.single.n-threads", 1))) {
                // a full backlog once the route starts
                send(context, "priced", products);
                CamelContext camelContext = context.getBean(CamelContext.class);
                camelContext.addRoutes(new RouteBuilder() {
                    @Override
                    public void configure() {
                        from("micronaut-rabbitmq:default?queues=price&autoDeclare=true").setBody(simple("price of ${body}"));
                        from("micronaut-rabbitmq:default?queues=priced&autoDeclare=true&prefetchCount=2000")
                            .to(ExchangePattern.InOut, "micronaut-rabbitmq:default?routingKey=price&persistent=false&replyTimeout=5s")
                            .convertBodyTo(String.class).to("mock:priced");
                    }
                });

                MockEndpoint mock = camelContext.getEndpoint("mock:priced", MockEndpoint.class);
                // in order, as the messages of a subscription are still processed one at a time
                mock.expectedBodiesReceived(products.stream().map(product -> "price of " + product).toList());
                mock.setResultWaitTime(60_000);
                mock.assertIsSatisfied();
            }
        }
    }

    private static void send(ApplicationContext context, String queue, List<String> bodies) throws IOException {
        ChannelPool channels = context.getBean(ChannelPool.class);
        Channel channel = channels.getChannel();
        try {
            channel.queueDeclare(queue, true, false, false, Map.of());
            for (String body : bodies) {
                channel.basicPublish("", queue, null, body.getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            channels.returnChannel(channel);
        }
    }
}
