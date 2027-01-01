import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
@Requires({ env: "docs-hazelcast" })
export class HazelcastRoutes extends RouteBuilder {

    configure(): void {
        // tag::routes[]
        this.from("direct:status")
            .to("hazelcast-map:orders?operation=put"); // <1>
        // end::routes[]
    }
}
