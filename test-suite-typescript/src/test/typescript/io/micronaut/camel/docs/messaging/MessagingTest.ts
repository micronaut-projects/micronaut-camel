import { DocsServices } from "java:io.micronaut.camel.testservices";
import { Property } from "java:io.micronaut.context.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { ConsumerTemplate, ProducerTemplate } from "java:org.apache.camel";
import { AfterAll, Assertions, Test } from "java:org.junit.jupiter.api";

// the docs-kafka environment starts a Kafka broker and configures Micronaut Kafka with it
// (see io.micronaut.camel.testservices.DocsServices)
@MicronautTest({ environments: ["docs-kafka"] })
@Property({ name: "spec.name", value: "MessagingTest" })
@ExecuteOn(TaskExecutors.BLOCKING)
export class MessagingTest {

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Inject
    private readonly consumerTemplate!: ConsumerTemplate;

    @AfterAll
    static stopKafka(): void {
        DocsServices.stopKafka();
    }

    @Test
    routesUseTheBrokersOfMicronautKafka(): void {
        this.producerTemplate.sendBody("direct:send-order", "order-1");

        Assertions.assertEquals("order-1", this.consumerTemplate.receiveBody("seda:shipping", 30_000, String));
    }
}
