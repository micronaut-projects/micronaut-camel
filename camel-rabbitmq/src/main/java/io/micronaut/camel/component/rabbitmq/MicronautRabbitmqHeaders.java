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

import org.apache.camel.spi.Metadata;

/**
 * The message headers of the {@code micronaut-rabbitmq} component. A consumer sets those of the
 * delivery and of the message properties. A producer reads {@link #EXCHANGE_OVERRIDE_NAME} and
 * {@link #ROUTING_OVERRIDE_KEY}, and those of the message properties except {@link #USER_ID} and
 * {@link #CLUSTER_ID}.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public final class MicronautRabbitmqHeaders {

    /** The exchange that a producer sends to, instead of the exchange of its endpoint. */
    @Metadata(label = "producer", javaType = "String")
    public static final String EXCHANGE_OVERRIDE_NAME = "CamelRabbitmqExchangeOverrideName";
    /** The routing key that a producer uses, instead of the routing key of its endpoint. */
    @Metadata(label = "producer", javaType = "String")
    public static final String ROUTING_OVERRIDE_KEY = "CamelRabbitmqRoutingOverrideKey";
    /** The exchange that the message was sent to. */
    @Metadata(label = "consumer", javaType = "String")
    public static final String EXCHANGE_NAME = "CamelRabbitmqExchangeName";
    /** The routing key that the message was sent with. */
    @Metadata(label = "consumer", javaType = "String")
    public static final String ROUTING_KEY = "CamelRabbitmqRoutingKey";
    /** Whether the message may have been delivered before. */
    @Metadata(label = "consumer", javaType = "Boolean")
    public static final String REDELIVERED = "CamelRabbitmqRedelivered";
    /** The delivery tag of the message. */
    @Metadata(label = "consumer", javaType = "Long")
    public static final String DELIVERY_TAG = "CamelRabbitmqDeliveryTag";
    /** The delivery mode: 1 for a transient message, 2 for a persistent one. */
    @Metadata(label = "common", javaType = "Integer")
    public static final String DELIVERY_MODE = "CamelRabbitmqDeliveryMode";
    /** The type of the message. */
    @Metadata(label = "common", javaType = "String")
    public static final String TYPE = "CamelRabbitmqType";
    /** The content type of the message. */
    @Metadata(label = "common", javaType = "String")
    public static final String CONTENT_TYPE = "CamelRabbitmqContentType";
    /** The content encoding of the message. */
    @Metadata(label = "common", javaType = "String")
    public static final String CONTENT_ENCODING = "CamelRabbitmqContentEncoding";
    /** The id of the message. */
    @Metadata(label = "common", javaType = "String")
    public static final String MESSAGE_ID = "CamelRabbitmqMessageId";
    /** The id that correlates a reply with its request. */
    @Metadata(label = "common", javaType = "String")
    public static final String CORRELATION_ID = "CamelRabbitmqCorrelationId";
    /** The queue that a reply is sent to. */
    @Metadata(label = "common", javaType = "String")
    public static final String REPLY_TO = "CamelRabbitmqReplyTo";
    /** The time to live of the message, in milliseconds. */
    @Metadata(label = "common", javaType = "String")
    public static final String EXPIRATION = "CamelRabbitmqExpiration";
    /** The time of the message, with a precision of a second. */
    @Metadata(label = "common", javaType = "java.util.Date")
    public static final String TIMESTAMP = "CamelRabbitmqTimestamp";
    /** The application that sent the message. */
    @Metadata(label = "common", javaType = "String")
    public static final String APP_ID = "CamelRabbitmqAppId";
    /** The priority of the message. */
    @Metadata(label = "common", javaType = "Integer")
    public static final String PRIORITY = "CamelRabbitmqPriority";
    /** The user that sent the message, which the broker has validated. */
    @Metadata(label = "consumer", javaType = "String")
    public static final String USER_ID = "CamelRabbitmqUserId";
    /** The cluster id of the message. */
    @Metadata(label = "consumer", javaType = "String")
    public static final String CLUSTER_ID = "CamelRabbitmqClusterId";

    private MicronautRabbitmqHeaders() {
    }
}
