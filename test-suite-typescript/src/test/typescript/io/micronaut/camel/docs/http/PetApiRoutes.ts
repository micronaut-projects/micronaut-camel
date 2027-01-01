import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
@Requires({ env: "docs-openapi" })
export class PetApiRoutes extends RouteBuilder {

    configure(): void {
        // tag::api[]
        this.restConfiguration()
            .contextPath("/api")
            .apiContextPath("/api-doc") // <1>
            .apiProperty("api.title", "Pet API")
            .apiProperty("api.version", "1.0.0");
        // end::api[]

        this.rest("/pets")
            .get().to("direct:pets");

        this.from("direct:pets")
            .setBody(this.constant("[]"));
    }
}
