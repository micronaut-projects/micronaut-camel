// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class OrderEventRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:place-order")
            .to("micronaut-event:io.micronaut.camel.docs.integrations.OrderPlaced"); // <1>

        this.from("micronaut-event:io.micronaut.camel.docs.integrations.OrderPlaced") // <2>
            .setBody(this.simple("placed ${body.item}"))
            .to("mock:placed");
    }
}
// end::routes[]
