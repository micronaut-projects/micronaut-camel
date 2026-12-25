import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
@Requires({ env: "docs-cluster" })
export class ReportRoutes extends RouteBuilder {

    configure(): void {
        // tag::routes[]
        this.from("master:reports:timer:reports?period=60000") // <1>
            .to("direct:report");
        // end::routes[]
    }
}
