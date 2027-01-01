// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { Exchange } from "java:org.apache.camel";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class HelloRoutes extends RouteBuilder {

    configure(): void {
        this.from("platform-http:/hello/{name}?httpMethodRestrict=GET") // <1>
            .setHeader(Exchange.CONTENT_TYPE, this.constant("text/plain"))
            .setBody(this.simple("Hello ${header.name}")); // <2>
    }
}
// end::routes[]
