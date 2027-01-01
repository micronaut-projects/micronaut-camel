// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { IllegalStateException } from "java:java.lang";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class OrderRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:order")
            .transacted()
            .idempotentConsumer(this.header("orderId")).idempotentRepository("processedOrders") // <1>
                .to("sql:insert into orders(id) values (:#orderId)")
                .filter(this.header("fail"))
                    .throwException(new IllegalStateException("Order failed")); // <2>
    }
}
// end::routes[]
