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
package io.micronaut.camel.docs.integrations;

import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.core.HazelcastInstance;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.component.hazelcast.HazelcastConstants;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@MicronautTest(environments = "docs-hazelcast", startApplication = false)
class HazelcastRoutesTest {

    @Inject
    ProducerTemplate producer;

    @Inject
    HazelcastInstance hazelcastInstance;

    @Test
    void putsTheBodyIntoTheMapOfTheMicronautInstance() {
        producer.sendBodyAndHeader("direct:status", "shipped", HazelcastConstants.OBJECT_ID, "order-1");

        assertEquals("shipped", hazelcastInstance.getMap("orders").get("order-1"));
    }

    @Factory
    @Requires(env = "docs-hazelcast")
    static class HazelcastConfigFactory {

        /**
         * @return A member that joins no other member
         */
        @Singleton
        Config hazelcastConfig() {
            Config config = new Config();
            config.setClusterName("docs-hazelcast");
            config.setProperty("hazelcast.phone.home.enabled", "false");
            JoinConfig join = config.getNetworkConfig().getJoin();
            join.getMulticastConfig().setEnabled(false);
            join.getAutoDetectionConfig().setEnabled(false);
            join.getTcpIpConfig().setEnabled(false);
            return config;
        }
    }
}
