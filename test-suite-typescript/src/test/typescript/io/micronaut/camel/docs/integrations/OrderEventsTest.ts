import { ApplicationEventPublisher } from "java:io.micronaut.context.event";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { CamelContext, ProducerTemplate } from "java:org.apache.camel";
import { MockEndpoint } from "java:org.apache.camel.component.mock";
import { Test } from "java:org.junit.jupiter.api";
import { OrderPlaced } from "./OrderPlaced";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class OrderEventsTest {

    @Inject
    private readonly camelContext!: CamelContext;

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Inject
    private readonly publisher!: ApplicationEventPublisher<OrderPlaced>;

    @Test
    routesPublishAndConsumeApplicationEvents(): void {
        const placed = this.camelContext.getEndpoint("mock:placed", MockEndpoint);
        placed.expectedBodiesReceived("placed book", "placed pen");

        this.producerTemplate.sendBody("direct:place-order", new OrderPlaced("book"));
        this.publisher.publishEvent(new OrderPlaced("pen"));

        placed.assertIsSatisfied();
    }
}
