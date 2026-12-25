import { Config } from "java:com.hazelcast.config";
import { HazelcastInstance } from "java:com.hazelcast.core";
import { Factory, Requires } from "java:io.micronaut.context.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { ProducerTemplate } from "java:org.apache.camel";
import { HazelcastConstants } from "java:org.apache.camel.component.hazelcast";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest({ environments: ["docs-hazelcast"], startApplication: false })
@ExecuteOn(TaskExecutors.BLOCKING)
export class HazelcastRoutesTest {

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Inject
    private readonly hazelcastInstance!: HazelcastInstance;

    @Test
    putsTheBodyIntoTheMapOfTheMicronautInstance(): void {
        this.producerTemplate.sendBodyAndHeader("direct:status", "shipped", HazelcastConstants.OBJECT_ID, "order-1");

        Assertions.assertEquals("shipped", this.hazelcastInstance.getMap("orders").get("order-1"));
    }
}

@Factory
@Requires({ env: "docs-hazelcast" })
export class HazelcastConfigFactory {

    // a member that joins no other member
    @Singleton
    hazelcastConfig(): Config {
        const config = new Config();
        config.setClusterName("docs-hazelcast");
        config.setProperty("hazelcast.phone.home.enabled", "false");
        const join = config.getNetworkConfig().getJoin();
        join.getMulticastConfig().setEnabled(false);
        join.getAutoDetectionConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return config;
    }
}
