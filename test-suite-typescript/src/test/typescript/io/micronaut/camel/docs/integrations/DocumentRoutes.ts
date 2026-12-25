// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class DocumentRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:archive-document")
            .to("object-storage:documents"); // <1>

        this.from("direct:read-document")
            .to("object-storage:documents?operation=get") // <2>
            .convertBodyTo(String);
    }
}
// end::routes[]
