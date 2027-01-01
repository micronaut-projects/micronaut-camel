import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
@Requires({ env: "docs-servlet" })
export class ServletRoutes extends RouteBuilder {

    configure(): void {
        // tag::routes[]
        this.from("servlet:hello") // <1>
            .setBody(this.simple("Hello ${header.name}"));

        this.restConfiguration().component("servlet"); // <2>
        this.rest("/orders").post().to("direct:order");
        // end::routes[]

        this.from("direct:order")
            .setBody(this.constant("accepted"));
    }
}
