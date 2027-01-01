// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class TicketRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:open-ticket")
            .to("bean-validator:ticket") // <1>
            .setBody(this.simple("opened ${body.title}"));
    }
}
// end::routes[]
