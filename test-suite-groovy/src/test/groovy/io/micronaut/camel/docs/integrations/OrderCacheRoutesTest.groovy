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
package io.micronaut.camel.docs.integrations

import io.lettuce.core.api.StatefulRedisConnection
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.test.support.TestPropertyProvider
import jakarta.inject.Inject
import org.apache.camel.FluentProducerTemplate
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

@MicronautTest
@Requires({ DockerClientFactory.instance().dockerAvailable })
class OrderCacheRoutesTest extends Specification implements TestPropertyProvider {

    @Shared
    GenericContainer redisContainer = new GenericContainer('redis:7.4-alpine').withExposedPorts(6379)

    @Inject
    FluentProducerTemplate producer

    @Inject
    StatefulRedisConnection<String, String> redis

    @Override
    Map<String, String> getProperties() {
        redisContainer.start()
        ['redis.uri': "redis://${redisContainer.host}:${redisContainer.getMappedPort(6379)}".toString()]
    }

    void cleanupSpec() {
        redisContainer.stop()
    }

    void 'orders are cached and counted'() {
        when:
        def cached = producer.to('direct:cache-order').withHeader('orderId', 1).withBody('2 books').send()

        then:
        !cached.exception
        producer.to('direct:find-order').withHeader('orderId', 1).request(String) == '2 books'
        redis.sync().get('order:1') == '2 books'
        new PollingConditions(timeout: 10).eventually {
            assert redis.sync().get('orders:count') == '1'
        }
    }
}
