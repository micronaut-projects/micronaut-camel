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

import com.hazelcast.config.Config
import com.hazelcast.core.HazelcastInstance
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.apache.camel.ProducerTemplate
import org.apache.camel.component.hazelcast.HazelcastConstants
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest(environments = ["docs-hazelcast"], startApplication = false)
class HazelcastRoutesTest {

    @Inject
    lateinit var producer: ProducerTemplate

    @Inject
    lateinit var hazelcastInstance: HazelcastInstance

    @Test
    fun putsTheBodyIntoTheMapOfTheMicronautInstance() {
        producer.sendBodyAndHeader("direct:status", "shipped", HazelcastConstants.OBJECT_ID, "order-1")

        assertEquals("shipped", hazelcastInstance.getMap<String, String>("orders")["order-1"])
    }

    @Factory
    @Requires(env = ["docs-hazelcast"])
    class HazelcastConfigFactory {

        // a member that joins no other member
        @Singleton
        fun hazelcastConfig(): Config {
            val config = Config()
            config.clusterName = "docs-hazelcast"
            config.setProperty("hazelcast.phone.home.enabled", "false")
            val join = config.networkConfig.join
            join.multicastConfig.isEnabled = false
            join.autoDetectionConfig.isEnabled = false
            join.tcpIpConfig.isEnabled = false
            return config
        }
    }
}
