// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";
// end::routes[]
import { Requires } from "java:io.micronaut.context.annotation";
// tag::routes[]

@Singleton
// end::routes[]
@Requires({ property: "spec.name", value: "MessagingTest" })
// tag::routes[]
export class OrderRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:send-order")
            .to("kafka:orders"); // <1>

        this.from("kafka:orders?groupId=shipping&autoOffsetReset=earliest") // <2>
            .to("seda:shipping");
    }
}
// end::routes[]
