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

import org.apache.camel.Category;
import org.apache.camel.Consumer;
import org.apache.camel.MultipleConsumersSupport;
import org.apache.camel.Processor;
import org.apache.camel.Producer;
import org.apache.camel.spi.Metadata;
import org.apache.camel.spi.UriEndpoint;
import org.apache.camel.spi.UriParam;
import org.apache.camel.spi.UriPath;
import org.apache.camel.support.DefaultEndpoint;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;

/**
 * An endpoint of the {@code micronaut-redis} component.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@UriEndpoint(scheme = MicronautRedisComponent.SCHEME, title = "Micronaut Redis", syntax = "micronaut-redis:command",
    category = {Category.CACHE, Category.MESSAGING}, headersClass = MicronautRedisHeaders.class)
// DefaultEndpoint compares endpoints by their URI, which holds their options
@SuppressWarnings("java:S2160")
public class MicronautRedisEndpoint extends DefaultEndpoint implements MultipleConsumersSupport {

    @UriPath
    @Metadata(required = true, description = "The Redis command, in any case: subscribe or psubscribe for a consumer.")
    private final RedisCommand command;
    @UriParam(description = "The name of the redis.servers.* server to use, by default the one of redis.uri or redis.uris.")
    private @Nullable String server;
    @UriParam(label = "producer", description = "The key, instead of the one of the CamelRedis.Key header.")
    private @Nullable String key;
    @UriParam(description = "The channels, or the patterns of psubscribe, separated by commas. A producer publishes to them instead of to the one of the CamelRedis.Channel header.")
    private @Nullable String channels;
    @UriParam(defaultValue = "false", description = "Whether values, and the names of keys and fields, are returned as bytes, rather than as UTF-8 text.")
    private boolean binary;
    @UriParam(label = "consumer", defaultValue = "1", description = "How many messages are processed at the same time. With more than one, their order may change.")
    private int concurrentConsumers = 1;
    @UriParam(label = "consumer", defaultValue = "1000", description = "How many messages wait to be processed. Those received beyond are dropped, with a warning, as Redis cannot be asked to wait.")
    private int queueSize = 1000;

    /**
     * @param uri       The URI
     * @param component The component
     * @param command   The command
     */
    MicronautRedisEndpoint(String uri, MicronautRedisComponent component, RedisCommand command) {
        super(uri, component);
        this.command = command;
    }

    @Override
    public MicronautRedisComponent getComponent() {
        return (MicronautRedisComponent) super.getComponent();
    }

    @Override
    public Producer createProducer() {
        if (command.isSubscription()) {
            throw new IllegalArgumentException("A producer cannot use the command " + command + ", which consumes messages");
        }
        return new MicronautRedisProducer(this);
    }

    @Override
    public Consumer createConsumer(Processor processor) throws Exception {
        if (!command.isSubscription()) {
            throw new IllegalArgumentException("A consumer needs the command subscribe or psubscribe, not " + command);
        }
        if (channelNames().isEmpty()) {
            throw new IllegalArgumentException("A consumer needs the channels option");
        }
        if (concurrentConsumers < 1 || queueSize < 1) {
            throw new IllegalArgumentException("The concurrentConsumers and queueSize options must be at least 1");
        }
        MicronautRedisConsumer consumer = new MicronautRedisConsumer(this, processor);
        configureConsumer(consumer);
        return consumer;
    }

    @Override
    public boolean isMultipleConsumersSupported() {
        return true;
    }

    /**
     * @return The command
     */
    public RedisCommand getCommand() {
        return command;
    }

    /**
     * @return The name of the server, or {@code null} for the default one
     */
    public @Nullable String getServer() {
        return server;
    }

    /**
     * @param server The name of the {@code redis.servers.*} server
     */
    public void setServer(@Nullable String server) {
        this.server = server;
    }

    /**
     * @return The key, or {@code null} for the one of the {@code CamelRedis.Key} header
     */
    public @Nullable String getKey() {
        return key;
    }

    /**
     * @param key The key, instead of the one of the {@code CamelRedis.Key} header
     */
    public void setKey(@Nullable String key) {
        this.key = key;
    }

    /**
     * @return The channels or patterns, separated by commas
     */
    public @Nullable String getChannels() {
        return channels;
    }

    /**
     * @param channels The channels or patterns, separated by commas
     */
    public void setChannels(@Nullable String channels) {
        this.channels = channels;
    }

    /**
     * @return Whether values are returned as bytes, rather than as UTF-8 text
     */
    public boolean isBinary() {
        return binary;
    }

    /**
     * @param binary Whether values are returned as bytes, rather than as UTF-8 text
     */
    public void setBinary(boolean binary) {
        this.binary = binary;
    }

    /**
     * @return How many messages are processed at the same time
     */
    public int getConcurrentConsumers() {
        return concurrentConsumers;
    }

    /**
     * @param concurrentConsumers How many messages are processed at the same time
     */
    public void setConcurrentConsumers(int concurrentConsumers) {
        this.concurrentConsumers = concurrentConsumers;
    }

    /**
     * @return How many messages wait to be processed
     */
    public int getQueueSize() {
        return queueSize;
    }

    /**
     * @param queueSize How many messages wait to be processed, beyond which they are dropped
     */
    public void setQueueSize(int queueSize) {
        this.queueSize = queueSize;
    }

    /**
     * @return The server of the endpoint
     */
    final RedisServer redisServer() {
        return getComponent().server(server);
    }

    /**
     * @return The channels or patterns
     */
    final List<String> channelNames() {
        return channels == null ? List.of() : Stream.of(channels.split(",")).map(String::trim).filter(name -> !name.isEmpty()).toList();
    }

    /**
     * @param value A value from Redis
     * @return The value for a message, as text or bytes
     */
    final @Nullable Object read(byte @Nullable [] value) {
        return value == null || binary ? value : new String(value, StandardCharsets.UTF_8);
    }
}
