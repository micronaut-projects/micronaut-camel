import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";
import { Order } from "./Order";

@Singleton
export class OrderRoutes extends RouteBuilder {

    configure(): void {
        // tag::validator[]
        this.from("direct:checked-orders")
            .to("json-validator:classpath:META-INF/schemas/order.schema.json") // <1>
            .to("mock:valid-orders");
        // end::validator[]

        // tag::resource[]
        this.from("direct:typed-orders")
            .to("json-validator:jsonschema:Order") // <1>
            .to("mock:valid-orders");
        // end::resource[]

        // tag::contract[]
        this.from("direct:contract-orders")
            .inputTypeWithValidate(Order) // <1>
            .to("mock:valid-orders");
        // end::contract[]
    }
}
