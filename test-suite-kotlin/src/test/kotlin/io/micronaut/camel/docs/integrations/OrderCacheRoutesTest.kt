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
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.micronaut.test.support.TestPropertyProvider
import jakarta.inject.Inject
import org.apache.camel.FluentProducerTemplate
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.GenericContainer
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.concurrent.TimeUnit

@MicronautTest
@Testcontainers(disabledWithoutDocker = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrderCacheRoutesTest : TestPropertyProvider {

    @Inject
    lateinit var producer: FluentProducerTemplate

    @Inject
    lateinit var redis: StatefulRedisConnection<String, String>

    override fun getProperties(): Map<String, String> {
        REDIS.start()
        return mapOf("redis.uri" to "redis://${REDIS.host}:${REDIS.getMappedPort(6379)}")
    }

    @AfterAll
    fun stopRedis() = REDIS.stop()

    @Test
    fun ordersAreCachedAndCounted() {
        assertNull(producer.to("direct:cache-order").withHeader("orderId", 1).withBody("2 books").send().exception)

        assertEquals("2 books", producer.to("direct:find-order").withHeader("orderId", 1).request(String::class.java))
        assertEquals("2 books", redis.async().get("order:1").get(10, TimeUnit.SECONDS))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (count() == null && System.nanoTime() < deadline) {
            Thread.sleep(20)
        }
        assertEquals("1", count())
    }

    private fun count(): String? = redis.async().get("orders:count").get(10, TimeUnit.SECONDS)

    companion object {
        val REDIS: GenericContainer<*> = GenericContainer("redis:7.4-alpine").withExposedPorts(6379)
    }
}
