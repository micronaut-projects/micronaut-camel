import { DocsServices } from "java:io.micronaut.camel.testservices";
import { Property } from "java:io.micronaut.context.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { ConsumerTemplate, ProducerTemplate } from "java:org.apache.camel";
import { AfterAll, Assertions, Test } from "java:org.junit.jupiter.api";

// the docs-rabbitmq environment starts a RabbitMQ broker and configures Micronaut RabbitMQ with it
// (see io.micronaut.camel.testservices.DocsServices)
@MicronautTest({ environments: ["docs-rabbitmq"] })
@Property({ name: "spec.name", value: "RabbitmqMessagingTest" })
@ExecuteOn(TaskExecutors.BLOCKING)
export class RabbitmqMessagingTest {

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Inject
    private readonly consumerTemplate!: ConsumerTemplate;

    @AfterAll
    static stopRabbitmq(): void {
        DocsServices.stopRabbitmq();
    }

    @Test
    routesUseTheConnectionOfMicronautRabbitmq(): void {
        this.producerTemplate.sendBody("direct:dispatch-order", "order-1");

        Assertions.assertEquals("order-1", this.consumerTemplate.receiveBody("seda:shipping", 30_000, String));
    }
}
