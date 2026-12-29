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
package io.micronaut.camel.hazelcast;

import com.hazelcast.cluster.Address;
import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.component.hazelcast.map.HazelcastMapComponent;
import org.apache.camel.component.hazelcast.queue.HazelcastQueueComponent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The {@code hazelcast-mode} option of the Hazelcast components decides whether they use the
 * Hazelcast instance of Micronaut, a member or a client.
 */
class HazelcastComponentCustomizerTest {

    private static final String CLUSTER = "camel-customizer-test";

    private static HazelcastInstance cluster;

    @BeforeAll
    static void startCluster() {
        cluster = Hazelcast.newHazelcastInstance(memberConfig());
    }

    @AfterAll
    static void stopCluster() {
        cluster.shutdown();
    }

    @Test
    void aComponentInClientModeDoesNotUseAMember() {
        try (ApplicationContext context = run("member", Map.of("camel.component.hazelcast-map.hazelcast-mode", "client"))) {
            CamelContext camelContext = context.getBean(CamelContext.class);
            HazelcastInstance member = context.getBean(HazelcastInstance.class);

            assertNull(camelContext.getComponent("hazelcast-map", HazelcastMapComponent.class).getHazelcastInstance());
            assertSame(member, camelContext.getComponent("hazelcast-queue", HazelcastQueueComponent.class).getHazelcastInstance());
        }
    }

    @Test
    void aComponentInClientModeUsesTheMicronautClient() {
        try (ApplicationContext context = run("client", Map.of(
            "camel.component.hazelcast-map.hazelcast-mode", "client",
            "camel.component.hazelcast-queue.hazelcast-mode", "node"))) {
            CamelContext camelContext = context.getBean(CamelContext.class);
            HazelcastInstance client = context.getBean(HazelcastInstance.class);

            assertSame(client, camelContext.getComponent("hazelcast-map", HazelcastMapComponent.class).getHazelcastInstance());
            // a member was asked for: the component starts its own
            assertNull(camelContext.getComponent("hazelcast-queue", HazelcastQueueComponent.class).getHazelcastInstance());
        }
    }

    @Test
    void aNamedComponentInNodeModeDoesNotUseTheMicronautClient() {
        String type = "#class:" + HazelcastMapComponent.class.getName();
        try (ApplicationContext context = run("client", Map.of(
            "camel.beans.audit", type,
            "camel.beans.audit.hazelcast-mode", "node",
            "camel.beans.archive", type,
            "camel.beans.archive.hazelcast-mode", "{{cluster.mode}}",
            "camel.component.hazelcast-queue.hazelcast-mode", "{{cluster.mode}}",
            "cluster.mode", "node",
            "camel.beans.reports", type))) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            // a member was asked for: the component starts its own
            assertNull(camelContext.getComponent("audit", HazelcastMapComponent.class).getHazelcastInstance());
            // likewise when the mode is a Camel placeholder
            assertNull(camelContext.getComponent("archive", HazelcastMapComponent.class).getHazelcastInstance());
            assertNull(camelContext.getComponent("hazelcast-queue", HazelcastQueueComponent.class).getHazelcastInstance());
            assertSame(context.getBean(HazelcastInstance.class),
                camelContext.getComponent("reports", HazelcastMapComponent.class).getHazelcastInstance());
        }
    }

    @Test
    void withoutAModeTheComponentsUseTheMicronautClient() {
        try (ApplicationContext context = run("client", Map.of())) {
            CamelContext camelContext = context.getBean(CamelContext.class);

            assertSame(context.getBean(HazelcastInstance.class),
                camelContext.getComponent("hazelcast-map", HazelcastMapComponent.class).getHazelcastInstance());
        }
    }

    private static ApplicationContext run(String instance, Map<String, Object> properties) {
        Map<String, Object> all = new HashMap<>(properties);
        all.put("spec.name", "HazelcastComponentCustomizerTest");
        all.put("test.hazelcast", instance);
        if ("client".equals(instance)) {
            // Micronaut connects a client to the cluster of the test
            Address address = cluster.getCluster().getLocalMember().getAddress();
            all.put("hazelcast.client.cluster-name", CLUSTER);
            all.put("hazelcast.client.network.addresses", address.getHost() + ':' + address.getPort());
            all.put("hazelcast.client.properties.hazelcast.phone.home.enabled", "false");
        }
        return ApplicationContext.run(all);
    }

    /**
     * @return A member that does not look for others
     */
    static Config memberConfig() {
        Config config = new Config();
        config.setClusterName(CLUSTER);
        config.setProperty("hazelcast.phone.home.enabled", "false");
        JoinConfig join = config.getNetworkConfig().getJoin();
        join.getMulticastConfig().setEnabled(false);
        join.getAutoDetectionConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return config;
    }

    @Factory
    @Requires(property = "spec.name", value = "HazelcastComponentCustomizerTest")
    static class HazelcastConfigs {

        /**
         * Micronaut starts a member of a cluster of its own.
         */
        @Singleton
        @Requires(property = "test.hazelcast", value = "member")
        Config member() {
            Config config = memberConfig();
            config.setClusterName(CLUSTER + "-member");
            return config;
        }
    }
}
