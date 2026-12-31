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
package io.micronaut.camel.docs.messaging.rabbitmq

import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.test.support.TestPropertyProvider
import jakarta.inject.Inject
import org.apache.camel.ConsumerTemplate
import org.apache.camel.ProducerTemplate
import org.testcontainers.DockerClientFactory
import org.testcontainers.rabbitmq.RabbitMQContainer
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification

@MicronautTest
@Property(name = 'spec.name', value = 'RabbitmqMessagingTest')
@Requires({ DockerClientFactory.instance().dockerAvailable })
class RabbitmqMessagingTest extends Specification implements TestPropertyProvider {

    @Shared
    RabbitMQContainer rabbit = new RabbitMQContainer('rabbitmq:3.13-management')

    @Inject
    ProducerTemplate producerTemplate

    @Inject
    ConsumerTemplate consumerTemplate

    @Override
    Map<String, String> getProperties() {
        rabbit.start()
        // what Micronaut RabbitMQ is configured with, here the broker of the test
        ['rabbitmq.host'    : rabbit.host,
         'rabbitmq.port'    : rabbit.amqpPort.toString(),
         'rabbitmq.username': rabbit.adminUsername,
         'rabbitmq.password': rabbit.adminPassword]
    }

    void cleanupSpec() {
        // the application context, and so Camel, is already stopped
        rabbit.stop()
    }

    void 'routes use the connection of Micronaut RabbitMQ'() {
        when:
        producerTemplate.sendBody('direct:dispatch-order', 'order-1')

        then:
        consumerTemplate.receiveBody('seda:shipping', 30_000, String) == 'order-1'
    }
}
