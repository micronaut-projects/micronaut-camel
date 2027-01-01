// tag::test[]
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { CamelExecutionException, EndpointInject, ProducerTemplate } from "java:org.apache.camel";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Checkout } from "./Checkout";
import { OrderConsumer } from "./OrderConsumer";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class AnnotationsTest {

    @Inject @EndpointInject("direct:orders") // <1>
    private readonly orders!: ProducerTemplate;

    @Inject
    private readonly checkout!: Checkout;

    @Inject
    private readonly consumer!: OrderConsumer;

    @Test
    ordersReachTheConsumer(): void {
        this.checkout.checkout("book=40");
        this.orders.sendBody("pen=2");

        const received = this.consumer.received().map(price => `${price.item}: ${price.amount}`);
        Assertions.assertEquals("book: 40, pen: 2", received.join(", "));
    }
    // end::test[]

    @Test
    malformedPricesAreRejected(): void {
        Assertions.assertThrows(CamelExecutionException, () => this.orders.sendBody("book=40x"));
    }
    // tag::test[]
}
// end::test[]
