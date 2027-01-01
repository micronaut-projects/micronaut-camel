// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class WelcomeRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:welcome")
            .setBody(this.simple("{{shop.welcome:Welcome}} ${body}")); // <1>
    }
}
// end::routes[]
