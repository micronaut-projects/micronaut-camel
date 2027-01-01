import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { CamelContext, CamelExecutionException, ProducerTemplate, ValidationException } from "java:org.apache.camel";
import { MockEndpoint } from "java:org.apache.camel.component.mock";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class OrderRoutesTest {

    @Inject
    private readonly camelContext!: CamelContext;

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Test
    validatesWithTheSchemaResource(): void {
        this.assertValidates("direct:checked-orders");
    }

    @Test
    validatesWithTheSchemaOfTheType(): void {
        this.assertValidates("direct:typed-orders");
    }

    @Test
    validatesTheInputType(): void {
        this.assertValidates("direct:contract-orders");
    }

    private assertValidates(uri: string): void {
        const orders = this.camelContext.getEndpoint("mock:valid-orders", MockEndpoint);
        orders.reset();
        orders.expectedMessageCount(1);

        this.producerTemplate.sendBody(uri, '{"id":"A-1","quantity":2}');

        orders.assertIsSatisfied();
        const e = Assertions.assertThrows(CamelExecutionException,
            () => this.producerTemplate.sendBody(uri, '{"id":"","quantity":0}'));
        Assertions.assertTrue(e.getCause() instanceof ValidationException);
        orders.assertIsSatisfied();
    }
}
