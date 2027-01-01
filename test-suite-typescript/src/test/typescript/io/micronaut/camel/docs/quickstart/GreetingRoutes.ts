// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton // <1>
export class GreetingRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:greet") // <2>
            .routeId("greet")
            .setBody(this.simple("Hello ${body}"))
            .to("log:greetings");
    }
}
// end::routes[]
