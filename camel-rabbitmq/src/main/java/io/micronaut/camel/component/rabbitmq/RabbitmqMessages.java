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
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.LongString;
import org.apache.camel.Exchange;
import org.apache.camel.InvalidPayloadException;
import org.apache.camel.Message;
import org.apache.camel.spi.HeaderFilterStrategy;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Converts between Camel messages and RabbitMQ messages.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
final class RabbitmqMessages {

    private static final Logger LOG = LoggerFactory.getLogger(RabbitmqMessages.class);
    private static final int MAX_DECIMAL_SCALE = 255;

    private RabbitmqMessages() {
    }

    /**
     * Sets the body and the headers of a Camel message from a RabbitMQ message.
     *
     * @param message    The Camel message
     * @param envelope   The envelope of the RabbitMQ message
     * @param properties The properties of the RabbitMQ message
     * @param body       The body of the RabbitMQ message
     * @param filter     Filters the headers of the RabbitMQ message
     */
    static void read(Message message, Envelope envelope, BasicProperties properties, byte[] body, HeaderFilterStrategy filter) {
        message.setBody(body);
        if (properties.getHeaders() != null) {
            properties.getHeaders().forEach((name, value) -> {
                Object header = readValue(value);
                if (!filter.applyFilterToExternalHeaders(name, header, message.getExchange())) {
                    message.setHeader(name, header);
                }
            });
        }
        set(message, MicronautRabbitmqHeaders.EXCHANGE_NAME, envelope.getExchange());
        set(message, MicronautRabbitmqHeaders.ROUTING_KEY, envelope.getRoutingKey());
        set(message, MicronautRabbitmqHeaders.REDELIVERED, envelope.isRedeliver());
        set(message, MicronautRabbitmqHeaders.DELIVERY_TAG, envelope.getDeliveryTag());
        set(message, MicronautRabbitmqHeaders.DELIVERY_MODE, properties.getDeliveryMode());
        set(message, MicronautRabbitmqHeaders.TYPE, properties.getType());
        set(message, MicronautRabbitmqHeaders.CONTENT_TYPE, properties.getContentType());
        set(message, MicronautRabbitmqHeaders.CONTENT_ENCODING, properties.getContentEncoding());
        set(message, MicronautRabbitmqHeaders.MESSAGE_ID, properties.getMessageId());
        set(message, MicronautRabbitmqHeaders.CORRELATION_ID, properties.getCorrelationId());
        set(message, MicronautRabbitmqHeaders.REPLY_TO, properties.getReplyTo());
        set(message, MicronautRabbitmqHeaders.EXPIRATION, properties.getExpiration());
        set(message, MicronautRabbitmqHeaders.TIMESTAMP, properties.getTimestamp());
        set(message, MicronautRabbitmqHeaders.APP_ID, properties.getAppId());
        set(message, MicronautRabbitmqHeaders.PRIORITY, properties.getPriority());
        set(message, MicronautRabbitmqHeaders.USER_ID, properties.getUserId());
        set(message, MicronautRabbitmqHeaders.CLUSTER_ID, properties.getClusterId());
    }

    /**
     * @param message The Camel message
     * @return The body of the RabbitMQ message, which is empty for a message without a body
     * @throws InvalidPayloadException if the body cannot be converted to bytes
     */
    static byte[] body(Message message) throws InvalidPayloadException {
        return message.getBody() == null ? new byte[0] : message.getMandatoryBody(byte[].class);
    }

    /**
     * Creates the properties of a RabbitMQ message from the headers of a Camel message.
     *
     * @param message The Camel message
     * @param filter  Filters the headers of the Camel message
     * @return The properties
     */
    static BasicProperties.Builder properties(Message message, HeaderFilterStrategy filter) {
        String contentType = message.getHeader(MicronautRabbitmqHeaders.CONTENT_TYPE, String.class);
        return new BasicProperties.Builder()
            .headers(headers(message, filter))
            .deliveryMode(message.getHeader(MicronautRabbitmqHeaders.DELIVERY_MODE, Integer.class))
            .type(message.getHeader(MicronautRabbitmqHeaders.TYPE, String.class))
            .contentType(contentType != null ? contentType : message.getHeader(Exchange.CONTENT_TYPE, String.class))
            .contentEncoding(message.getHeader(MicronautRabbitmqHeaders.CONTENT_ENCODING, String.class))
            .messageId(message.getHeader(MicronautRabbitmqHeaders.MESSAGE_ID, String.class))
            .correlationId(message.getHeader(MicronautRabbitmqHeaders.CORRELATION_ID, String.class))
            .replyTo(message.getHeader(MicronautRabbitmqHeaders.REPLY_TO, String.class))
            .expiration(message.getHeader(MicronautRabbitmqHeaders.EXPIRATION, String.class))
            .timestamp(message.getHeader(MicronautRabbitmqHeaders.TIMESTAMP, Date.class))
            .appId(message.getHeader(MicronautRabbitmqHeaders.APP_ID, String.class))
            .priority(message.getHeader(MicronautRabbitmqHeaders.PRIORITY, Integer.class));
    }

    /**
     * Creates the properties of the reply to a request. The message of the route still has the headers of
     * the request: the properties that describe the request, such as its id and its expiration, are those
     * of the reply only when the route has changed them, while a reply keeps the content type and encoding
     * of the request like the reply of a Camel HTTP endpoint.
     *
     * @param message The Camel message
     * @param request The properties of the request
     * @param filter  Filters the headers of the Camel message
     * @return The properties
     */
    static BasicProperties reply(Message message, BasicProperties request, HeaderFilterStrategy filter) {
        BasicProperties reply = properties(message, filter).build();
        return reply.builder()
            .correlationId(request.getCorrelationId())
            .replyTo(null)
            .deliveryMode(changed(reply.getDeliveryMode(), request.getDeliveryMode()))
            .type(changed(reply.getType(), request.getType()))
            .messageId(changed(reply.getMessageId(), request.getMessageId()))
            .expiration(changed(reply.getExpiration(), request.getExpiration()))
            .timestamp(changed(reply.getTimestamp(), request.getTimestamp()))
            .appId(changed(reply.getAppId(), request.getAppId()))
            .priority(changed(reply.getPriority(), request.getPriority()))
            .build();
    }

    private static <T> @Nullable T changed(@Nullable T value, @Nullable T original) {
        return value != null && !value.equals(original) ? value : null;
    }

    private static void set(Message message, String name, @Nullable Object value) {
        if (value != null) {
            message.setHeader(name, value);
        } else {
            // the reply to a request is read into the message of the request
            message.removeHeader(name);
        }
    }

    private static Map<String, Object> headers(Message message, HeaderFilterStrategy filter) {
        Map<String, Object> headers = new LinkedHashMap<>();
        message.getHeaders().forEach((name, value) -> {
            if (!filter.applyFilterToCamelHeaders(name, value, message.getExchange())) {
                Object header = writeValue(value);
                if (header != null) {
                    headers.put(name, header);
                } else if (value != null) {
                    LOG.debug("Not sending the header {}: RabbitMQ has no type for a {}", name, value.getClass().getName());
                }
            }
        });
        return headers;
    }

    private static @Nullable Object readValue(@Nullable Object value) {
        if (value instanceof LongString string) {
            return string.toString();
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> values = new LinkedHashMap<>();
            map.forEach((key, element) -> values.put(key, readValue(element)));
            return values;
        }
        if (value instanceof List<?> list) {
            List<Object> values = new ArrayList<>(list.size());
            list.forEach(element -> values.add(readValue(element)));
            return values;
        }
        return value;
    }

    /**
     * @param value The value of a Camel header
     * @return The value for the RabbitMQ client, which refuses a message with a header of another type, or
     * {@code null} if there is none
     */
    private static @Nullable Object writeValue(@Nullable Object value) {
        return switch (value) {
            case null -> null;
            case String _, LongString _, Integer _, Long _, Short _, Byte _, Boolean _, Double _, Float _, Date _, byte[] _ -> value;
            case BigDecimal decimal when isEncodable(decimal) -> decimal;
            case Number _, CharSequence _, Character _, Enum<?> _, UUID _ -> value.toString();
            case Map<?, ?> map -> {
                Map<String, Object> values = new LinkedHashMap<>();
                map.forEach((key, element) -> {
                    Object written = writeValue(element);
                    if (key != null && written != null) {
                        values.put(key.toString(), written);
                    }
                });
                yield values;
            }
            case Collection<?> collection -> {
                List<Object> values = new ArrayList<>(collection.size());
                collection.forEach(element -> {
                    Object written = writeValue(element);
                    if (written != null) {
                        values.add(written);
                    }
                });
                yield values;
            }
            default -> null;
        };
    }

    /**
     * An AMQP decimal has a scale of 8 bits and a value of 32 bits.
     */
    private static boolean isEncodable(BigDecimal decimal) {
        return decimal.scale() >= 0 && decimal.scale() <= MAX_DECIMAL_SCALE && decimal.unscaledValue().bitLength() < Integer.SIZE;
    }
}
