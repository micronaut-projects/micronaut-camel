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
import io.micronaut.core.annotation.ReflectiveAccess;
import org.apache.camel.Category;
import org.apache.camel.Consumer;
import org.apache.camel.MultipleConsumersSupport;
import org.apache.camel.Processor;
import org.apache.camel.Producer;
import org.apache.camel.spi.HeaderFilterStrategy;
import org.apache.camel.spi.HeaderFilterStrategyAware;
import org.apache.camel.spi.Metadata;
import org.apache.camel.spi.UriEndpoint;
import org.apache.camel.spi.UriParam;
import org.apache.camel.spi.UriPath;
import org.apache.camel.support.DefaultEndpoint;
import org.apache.camel.support.DefaultHeaderFilterStrategy;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * An endpoint of the {@code micronaut-rabbitmq} component.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@UriEndpoint(scheme = MicronautRabbitmqComponent.SCHEME, title = "Micronaut RabbitMQ", syntax = "micronaut-rabbitmq:exchangeName",
    category = Category.MESSAGING, headersClass = MicronautRabbitmqHeaders.class)
@ReflectiveAccess
// DefaultEndpoint compares endpoints by their URI, which holds their options
@SuppressWarnings("java:S2160")
public class MicronautRabbitmqEndpoint extends DefaultEndpoint implements HeaderFilterStrategyAware, MultipleConsumersSupport {

    /**
     * The name of the default exchange in the URI of an endpoint.
     */
    static final String DEFAULT_EXCHANGE = "default";

    private static final String EXCHANGE_ARGUMENTS = "exchange.";
    private static final String QUEUE_ARGUMENTS = "queue.";
    private static final String BINDING_ARGUMENTS = "binding.";
    private static final String CONSUMER_ARGUMENTS = "consumer.";
    // an unsigned short in the protocol
    private static final int MAX_PREFETCH_COUNT = 65_535;

    @UriPath
    @Metadata(required = true, description = "The exchange to send messages to, and that the queues of a consumer are bound to. Use default for the default exchange.")
    private final String exchangeName;
    @UriParam(description = "The name of the Micronaut RabbitMQ connection to use, by default the only one, the primary one or the one named default.")
    private @Nullable String connection;
    @UriParam(description = "The queues to consume messages from, separated by commas. A producer declares them with autoDeclare.")
    private @Nullable String queues;
    @UriParam(description = "The routing key of the messages that a producer sends, and of the bindings that are declared.")
    private @Nullable String routingKey;
    @UriParam(label = "advanced", defaultValue = "direct", description = "The type of the exchange that is declared.")
    private String exchangeType = "direct";
    @UriParam(defaultValue = "false", description = "Whether to declare the exchange, the queues and the bindings between them.")
    private boolean autoDeclare;
    @UriParam(label = "advanced", defaultValue = "true", description = "Whether the exchange and the queues that are declared survive a restart of the broker.")
    private boolean durable = true;
    @UriParam(label = "advanced", defaultValue = "false", description = "Whether the exchange and the queues that are declared are deleted once they are no longer used.")
    private boolean autoDelete;
    @UriParam(label = "advanced", prefix = "arg.", multiValue = true, description = "The arguments of what is declared: arg.exchange.*, arg.queue.* and arg.binding.*, and of the consumers: arg.consumer.*.")
    private Map<String, Object> args = Map.of();
    @UriParam(label = "consumer", defaultValue = "AUTO", description = "Whether a message is acknowledged once the route has processed it, or by the broker when it sends it.")
    private AcknowledgeMode acknowledgeMode = AcknowledgeMode.AUTO;
    @UriParam(label = "consumer", defaultValue = "false", description = "Whether a message that the route fails to process goes back to its queue, rather than to its dead letter exchange if any.")
    private boolean requeue;
    @UriParam(label = "consumer", defaultValue = "false", description = "Whether the queues have no other consumers. It needs concurrentConsumers to be 1.")
    private boolean exclusive;
    @UriParam(label = "consumer", defaultValue = "250", description = "How many unacknowledged messages the broker sends to each consumer of a queue.")
    private int prefetchCount = 250;
    @UriParam(label = "consumer", defaultValue = "1", description = "How many messages of each queue are processed at the same time.")
    private int concurrentConsumers = 1;
    @UriParam(label = "consumer", defaultValue = "false", description = "Whether to send no reply to a message that asks for one.")
    private boolean disableReplyTo;
    @UriParam(label = "producer", defaultValue = "true", description = "Whether to wait until the broker confirms a message.")
    private boolean confirm = true;
    @UriParam(label = "producer", description = "How long to wait for the broker to confirm a message, by default the confirm timeout of the Micronaut RabbitMQ connection.")
    private @Nullable Duration confirmTimeout;
    @UriParam(label = "producer", defaultValue = "false", description = "Whether a message that reaches no queue fails the exchange. It needs confirm.")
    private boolean mandatory;
    @UriParam(label = "producer", defaultValue = "true", description = "Whether messages survive a restart of the broker, in a durable queue.")
    private boolean persistent = true;
    @UriParam(label = "producer", description = "How long to wait for a reply, by default the RPC timeout of the Micronaut RabbitMQ connection.")
    private @Nullable Duration replyTimeout;
    @UriParam(label = "common", description = "Filters the headers between Camel messages and RabbitMQ messages.")
    private HeaderFilterStrategy headerFilterStrategy = new DefaultHeaderFilterStrategy();

    /**
     * @param uri          The URI
     * @param component    The component
     * @param exchangeName The name of the exchange
     */
    MicronautRabbitmqEndpoint(String uri, MicronautRabbitmqComponent component, String exchangeName) {
        super(uri, component);
        this.exchangeName = exchangeName;
    }

    @Override
    public MicronautRabbitmqComponent getComponent() {
        return (MicronautRabbitmqComponent) super.getComponent();
    }

    @Override
    public Producer createProducer() {
        if (mandatory && !confirm) {
            throw new IllegalArgumentException("The mandatory option needs the confirm option: a message that reaches no queue is"
                + " reported before it is confirmed");
        }
        return new MicronautRabbitmqProducer(this);
    }

    @Override
    public Consumer createConsumer(Processor processor) throws Exception {
        if (queueNames().isEmpty()) {
            throw new IllegalArgumentException("A consumer needs the queues option");
        }
        if (concurrentConsumers < 1) {
            throw new IllegalArgumentException("The concurrentConsumers option must be at least 1");
        }
        if (exclusive && concurrentConsumers > 1) {
            // each of them is a consumer of its own for the broker, which refuses all but the first
            throw new IllegalArgumentException("The exclusive option needs the concurrentConsumers option to be 1: a queue with an"
                + " exclusive consumer has no other consumers");
        }
        if (acknowledgeMode != AcknowledgeMode.NONE && prefetchCount < 1) {
            // the broker takes zero for no limit, so the whole queue may end up in memory
            throw new IllegalArgumentException("The prefetchCount option must be at least 1, unless acknowledgeMode is none");
        }
        if (prefetchCount < 0 || prefetchCount > MAX_PREFETCH_COUNT) {
            // the client refuses it only once a channel is open
            throw new IllegalArgumentException("The prefetchCount option must be at most " + MAX_PREFETCH_COUNT + ", and not negative");
        }
        MicronautRabbitmqConsumer consumer = new MicronautRabbitmqConsumer(this, processor);
        configureConsumer(consumer);
        return consumer;
    }

    @Override
    public boolean isMultipleConsumersSupported() {
        return true;
    }

    /**
     * @return The name of the exchange for the broker, which is empty for the default exchange
     */
    final String exchange() {
        return DEFAULT_EXCHANGE.equals(exchangeName) ? "" : exchangeName;
    }

    /**
     * @return The names of the queues, each once: {@code concurrentConsumers} is for several consumers of a queue
     */
    final List<String> queueNames() {
        return queues == null ? List.of() : Stream.of(queues.split(",")).map(String::trim).filter(name -> !name.isEmpty()).distinct().toList();
    }

    /**
     * @return The connection of Micronaut RabbitMQ that the endpoint uses
     */
    final RabbitmqBroker broker() {
        RabbitmqBroker broker = getComponent().broker(connection);
        return new RabbitmqBroker(
            broker.channels(),
            confirmTimeout != null ? confirmTimeout : broker.confirmTimeout(),
            replyTimeout != null ? replyTimeout : broker.replyTimeout()
        );
    }

    /**
     * Declares the exchange, queues and the bindings between them, with {@code autoDeclare}. The default
     * exchange and those of the broker, {@code amq.*}, exist already, and every queue is bound to the
     * default exchange.
     *
     * @param channel    The channel
     * @param queueNames The queues
     * @throws IOException if the broker refuses a declaration
     */
    final void declare(Channel channel, List<String> queueNames) throws IOException {
        if (!autoDeclare) {
            return;
        }
        String exchange = exchange();
        if (!exchange.isEmpty() && !exchange.startsWith("amq.")) {
            channel.exchangeDeclare(exchange, exchangeType, durable, autoDelete, arguments(EXCHANGE_ARGUMENTS));
        }
        for (String queue : queueNames) {
            channel.queueDeclare(queue, durable, false, autoDelete, arguments(QUEUE_ARGUMENTS));
            if (!exchange.isEmpty()) {
                channel.queueBind(queue, exchange, routingKey != null ? routingKey : "", arguments(BINDING_ARGUMENTS));
            }
        }
    }

    /**
     * Declares what {@link #declare(Channel, List)} declares, without waiting for the broker, which
     * handles what is sent on a channel in order. It closes the channel if it refuses a declaration.
     *
     * @param channel    The channel
     * @param queueNames The queues
     * @throws IOException if the connection fails
     */
    final void declareWithoutWaiting(Channel channel, List<String> queueNames) throws IOException {
        if (!autoDeclare) {
            return;
        }
        String exchange = exchange();
        if (!exchange.isEmpty() && !exchange.startsWith("amq.")) {
            channel.exchangeDeclareNoWait(exchange, exchangeType, durable, autoDelete, false, arguments(EXCHANGE_ARGUMENTS));
        }
        for (String queue : queueNames) {
            channel.queueDeclareNoWait(queue, durable, false, autoDelete, arguments(QUEUE_ARGUMENTS));
            if (!exchange.isEmpty()) {
                channel.queueBindNoWait(queue, exchange, routingKey != null ? routingKey : "", arguments(BINDING_ARGUMENTS));
            }
        }
    }

    /**
     * @return The arguments of the consumers
     */
    final Map<String, Object> consumerArguments() {
        return arguments(CONSUMER_ARGUMENTS);
    }

    /**
     * The options of a URI are text, but the broker expects numbers and booleans, for example for
     * {@code x-message-ttl}. The names of a dead letter exchange and routing key are text even when they
     * are digits, and so are the arguments of a binding, which a headers exchange compares with headers.
     */
    private Map<String, Object> arguments(String prefix) {
        Map<String, Object> arguments = new LinkedHashMap<>();
        args.forEach((key, value) -> {
            if (key.startsWith(prefix)) {
                String name = key.substring(prefix.length());
                boolean text = prefix.equals(BINDING_ARGUMENTS) || name.startsWith("x-dead-letter-");
                arguments.put(name, !text && value instanceof String string ? typed(string) : value);
            }
        });
        return arguments;
    }

    private static Object typed(String value) {
        if ("true".equals(value) || "false".equals(value)) {
            return Boolean.valueOf(value);
        }
        if (!value.matches("-?\\d{1,18}")) {
            return value;
        }
        long number = Long.parseLong(value);
        if (number == (int) number) {
            return (int) number;
        }
        return number;
    }

    /**
     * @return The name of the exchange, {@code default} for the default exchange
     */
    public String getExchangeName() {
        return exchangeName;
    }

    /**
     * @return The name of the Micronaut RabbitMQ connection, or {@code null} for the default one
     */
    public @Nullable String getConnection() {
        return connection;
    }

    /**
     * @param connection The name of the Micronaut RabbitMQ connection
     */
    public void setConnection(@Nullable String connection) {
        this.connection = connection;
    }

    /**
     * @return The queues, separated by commas
     */
    public @Nullable String getQueues() {
        return queues;
    }

    /**
     * @param queues The queues, separated by commas
     */
    public void setQueues(@Nullable String queues) {
        this.queues = queues;
    }

    /**
     * @return The routing key
     */
    public @Nullable String getRoutingKey() {
        return routingKey;
    }

    /**
     * @param routingKey The routing key
     */
    public void setRoutingKey(@Nullable String routingKey) {
        this.routingKey = routingKey;
    }

    /**
     * @return The type of the exchange that is declared
     */
    public String getExchangeType() {
        return exchangeType;
    }

    /**
     * @param exchangeType The type of the exchange that is declared
     */
    public void setExchangeType(String exchangeType) {
        this.exchangeType = exchangeType;
    }

    /**
     * @return Whether the exchange, queues and bindings are declared
     */
    public boolean isAutoDeclare() {
        return autoDeclare;
    }

    /**
     * @param autoDeclare Whether to declare the exchange, queues and bindings
     */
    public void setAutoDeclare(boolean autoDeclare) {
        this.autoDeclare = autoDeclare;
    }

    /**
     * @return Whether what is declared survives a restart of the broker
     */
    public boolean isDurable() {
        return durable;
    }

    /**
     * @param durable Whether what is declared survives a restart of the broker
     */
    public void setDurable(boolean durable) {
        this.durable = durable;
    }

    /**
     * @return Whether what is declared is deleted once it is no longer used
     */
    public boolean isAutoDelete() {
        return autoDelete;
    }

    /**
     * @param autoDelete Whether what is declared is deleted once it is no longer used
     */
    public void setAutoDelete(boolean autoDelete) {
        this.autoDelete = autoDelete;
    }

    /**
     * @return The arguments of what is declared and of the consumers
     */
    public Map<String, Object> getArgs() {
        return args;
    }

    /**
     * @param args The arguments, whose names start with {@code exchange.}, {@code queue.}, {@code binding.}
     *             or {@code consumer.}
     */
    public void setArgs(Map<String, Object> args) {
        this.args = args;
    }

    /**
     * @return How messages are acknowledged
     */
    public AcknowledgeMode getAcknowledgeMode() {
        return acknowledgeMode;
    }

    /**
     * @param acknowledgeMode How messages are acknowledged
     */
    public void setAcknowledgeMode(AcknowledgeMode acknowledgeMode) {
        this.acknowledgeMode = acknowledgeMode;
    }

    /**
     * @return Whether a message that the route fails to process goes back to its queue
     */
    public boolean isRequeue() {
        return requeue;
    }

    /**
     * @param requeue Whether a message that the route fails to process goes back to its queue
     */
    public void setRequeue(boolean requeue) {
        this.requeue = requeue;
    }

    /**
     * @return Whether the queues have no other consumers
     */
    public boolean isExclusive() {
        return exclusive;
    }

    /**
     * @param exclusive Whether the queues have no other consumers
     */
    public void setExclusive(boolean exclusive) {
        this.exclusive = exclusive;
    }

    /**
     * @return How many unacknowledged messages the broker sends to each consumer of a queue
     */
    public int getPrefetchCount() {
        return prefetchCount;
    }

    /**
     * @param prefetchCount How many unacknowledged messages the broker sends to each consumer of a queue
     */
    public void setPrefetchCount(int prefetchCount) {
        this.prefetchCount = prefetchCount;
    }

    /**
     * @return How many messages of each queue are processed at the same time
     */
    public int getConcurrentConsumers() {
        return concurrentConsumers;
    }

    /**
     * @param concurrentConsumers How many messages of each queue are processed at the same time
     */
    public void setConcurrentConsumers(int concurrentConsumers) {
        this.concurrentConsumers = concurrentConsumers;
    }

    /**
     * @return Whether no reply is sent to a message that asks for one
     */
    public boolean isDisableReplyTo() {
        return disableReplyTo;
    }

    /**
     * @param disableReplyTo Whether to send no reply to a message that asks for one
     */
    public void setDisableReplyTo(boolean disableReplyTo) {
        this.disableReplyTo = disableReplyTo;
    }

    /**
     * @return Whether a producer waits until the broker confirms a message
     */
    public boolean isConfirm() {
        return confirm;
    }

    /**
     * @param confirm Whether a producer waits until the broker confirms a message
     */
    public void setConfirm(boolean confirm) {
        this.confirm = confirm;
    }

    /**
     * @return How long to wait for a confirmation, or {@code null} for the confirm timeout of the connection
     */
    public @Nullable Duration getConfirmTimeout() {
        return confirmTimeout;
    }

    /**
     * @param confirmTimeout How long to wait for a confirmation
     */
    public void setConfirmTimeout(@Nullable Duration confirmTimeout) {
        this.confirmTimeout = confirmTimeout;
    }

    /**
     * @return Whether a message that reaches no queue fails the exchange
     */
    public boolean isMandatory() {
        return mandatory;
    }

    /**
     * @param mandatory Whether a message that reaches no queue fails the exchange
     */
    public void setMandatory(boolean mandatory) {
        this.mandatory = mandatory;
    }

    /**
     * @return Whether messages survive a restart of the broker
     */
    public boolean isPersistent() {
        return persistent;
    }

    /**
     * @param persistent Whether messages survive a restart of the broker
     */
    public void setPersistent(boolean persistent) {
        this.persistent = persistent;
    }

    /**
     * @return How long to wait for a reply, or {@code null} for the RPC timeout of the connection
     */
    public @Nullable Duration getReplyTimeout() {
        return replyTimeout;
    }

    /**
     * @param replyTimeout How long to wait for a reply
     */
    public void setReplyTimeout(@Nullable Duration replyTimeout) {
        this.replyTimeout = replyTimeout;
    }

    @Override
    public HeaderFilterStrategy getHeaderFilterStrategy() {
        return headerFilterStrategy;
    }

    @Override
    public void setHeaderFilterStrategy(HeaderFilterStrategy headerFilterStrategy) {
        this.headerFilterStrategy = headerFilterStrategy;
    }
}
