import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
@Requires({ env: "docs-pubsub" })
export class PubSubRoutes extends RouteBuilder {

    configure(): void {
        // tag::routes[]
        this.from("google-pubsub:{{gcp.project-id}}:orders-subscription") // <1>
            .to("direct:order");
        // end::routes[]
    }
}
