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
import com.rabbitmq.client.Delivery;
import com.rabbitmq.client.Envelope;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The order in which a request is confirmed and answered, which a broker does not let a test choose.
 */
class RabbitmqPublicationTest {

    private final Channel channel = (Channel) Proxy.newProxyInstance(Channel.class.getClassLoader(), new Class<?>[] {Channel.class},
        (_, method, _) -> method.getReturnType() == boolean.class ? true : null);
    private final Delivery reply = new Delivery(new Envelope(1, false, "", ""), new BasicProperties(), new byte[0]);

    @Test
    void aRequestThatIsRefusedAfterItsReplyFails() {
        RabbitmqPublication publication = new RabbitmqPublication(channel, 2, true);

        publication.handleReply(reply);
        // of another message
        publication.handleAck(1, true);
        assertFalse(publication.outcome().isDone());
        publication.handleNack(2, false);

        assertTrue(publication.outcome().isCompletedExceptionally());
    }

    @Test
    void aRequestNeedsItsConfirmationAndItsReplyInAnyOrder() {
        RabbitmqPublication confirmedFirst = new RabbitmqPublication(channel, 1, true);
        confirmedFirst.handleAck(1, false);
        assertFalse(confirmedFirst.outcome().isDone());
        confirmedFirst.handleReply(reply);
        assertSame(reply, confirmedFirst.outcome().join());

        RabbitmqPublication answeredFirst = new RabbitmqPublication(channel, 1, true);
        answeredFirst.handleReply(reply);
        assertFalse(answeredFirst.outcome().isDone());
        answeredFirst.handleAck(1, false);
        assertSame(reply, answeredFirst.outcome().join());
    }

    @Test
    void aRequestWithoutConfirmationNeedsItsReplyOnly() {
        RabbitmqPublication publication = new RabbitmqPublication(channel, 0, true);
        publication.handleNack(1, true);
        assertFalse(publication.outcome().isDone());
        publication.handleReply(reply);
        assertSame(reply, publication.outcome().join());
    }

    @Test
    void aMessageNeedsItsConfirmationOnly() {
        RabbitmqPublication publication = new RabbitmqPublication(channel, 1, false);
        assertFalse(publication.outcome().isDone());
        publication.handleAck(1, false);
        assertNull(publication.outcome().join());
    }
}
