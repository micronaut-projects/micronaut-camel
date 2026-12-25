// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { Map } from "java:java.util";
import { CamelAuthorizationException, Exchange } from "java:org.apache.camel";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class AdminRoutes extends RouteBuilder {

    configure(): void {
        this.rest("/admin")
            .get("/stats").to("direct:admin-stats"); // <1>

        this.from("direct:admin-stats")
            .onException(CamelAuthorizationException) // <2>
                .handled(true)
                .setHeader(Exchange.HTTP_RESPONSE_CODE, this.constant(403))
                .setBody(this.constant("Forbidden"))
            .end()
            .policy("adminPolicy") // <3>
            .setBody(this.constant(Map.of("orders", 42)));
    }
}
// end::routes[]
