// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class OrderRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:submit-order").routeId("submit-order")
            .to("micrometer:counter:orders.placed") // <1>
            .setBody(this.simple("Order ${body} placed"));
    }
}
// end::routes[]
