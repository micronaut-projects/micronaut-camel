// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class GreeterRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:hi")
            .to("bean:greeter?method=greet"); // <1>
    }
}
// end::routes[]
