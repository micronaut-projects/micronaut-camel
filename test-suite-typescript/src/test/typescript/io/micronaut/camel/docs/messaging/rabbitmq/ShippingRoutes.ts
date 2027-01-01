import { Requires } from "java:io.micronaut.context.annotation";
// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
// end::routes[]
@Requires({ property: "spec.name", value: "RabbitmqMessagingTest" })
// tag::routes[]
export class ShippingRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:dispatch-order")
            .to("micronaut-rabbitmq:orders?routingKey=placed"); // <1>

        this.from("micronaut-rabbitmq:orders?queues=shipping&routingKey=placed&autoDeclare=true") // <2>
            .to("seda:shipping");
    }
}
// end::routes[]
