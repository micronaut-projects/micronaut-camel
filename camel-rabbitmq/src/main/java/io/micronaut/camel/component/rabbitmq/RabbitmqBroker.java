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

import io.micronaut.rabbitmq.connect.ChannelPool;

import java.time.Duration;

/**
 * A connection of Micronaut RabbitMQ.
 *
 * @param channels       The channels of the connection
 * @param confirmTimeout How long to wait for the broker to confirm a message
 * @param replyTimeout   How long to wait for a reply
 * @author Graeme Rocher
 * @since 1.0.0
 */
record RabbitmqBroker(ChannelPool channels, Duration confirmTimeout, Duration replyTimeout) {
}
