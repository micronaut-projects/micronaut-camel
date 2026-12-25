// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { Integer } from "java:java.lang";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class InventoryRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:check-stock")
            .setHeader("CamelHttpPath", this.header("item"))
            .to("micronaut-http:inventory/stock?warehouse=north") // <1>
            .convertBodyTo(Integer);
    }
}
// end::routes[]
