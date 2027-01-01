import { Property } from "java:io.micronaut.context.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { CamelContext, ProducerTemplate } from "java:org.apache.camel";
import { SedaComponent } from "java:org.apache.camel.component.seda";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { QueueMonitor } from "./QueueMonitor";

@MicronautTest
@Property({ name: "camel.main.name", value: "shop" })
@Property({ name: "camel.component.seda.queue-size", value: "500" })
@Property({ name: "shop.welcome", value: "Bonjour" })
@ExecuteOn(TaskExecutors.BLOCKING)
export class ConfigurationTest {

    @Inject
    private readonly camelContext!: CamelContext;

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Inject
    private readonly queueMonitor!: QueueMonitor;

    @Test
    camelIsConfiguredFromMicronautConfiguration(): void {
        Assertions.assertEquals("shop", this.camelContext.getName());
        Assertions.assertEquals(500, this.camelContext.getComponent("seda", SedaComponent).getQueueSize());
    }

    @Test
    beansCanRequireACamelComponent(): void {
        Assertions.assertEquals(500, this.queueMonitor.queueSize());
    }

    @Test
    placeholdersResolveFromMicronautConfiguration(): void {
        Assertions.assertEquals("Bonjour Fred", this.producerTemplate.requestBody("direct:welcome", "Fred", String));
    }
}
