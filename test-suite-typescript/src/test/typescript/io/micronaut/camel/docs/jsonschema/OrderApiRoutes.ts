import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";
import { Order } from "./Order";

@Singleton
@Requires({ env: "docs-jsonschema-api" })
export class OrderApiRoutes extends RouteBuilder {

    configure(): void {
        this.restConfiguration().apiContextPath("/api-doc");

        // tag::api[]
        this.rest("/orders")
            .post().type(Order).outType(Order) // <1>
            .to("direct:order");
        // end::api[]

        this.from("direct:order")
            .log("${body}");
    }
}
