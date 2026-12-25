// declares the types of the routes, so that the compiler checks what follows transacted() (see the guide)
import type { ProcessorDefinition } from "java:org.apache.camel.model";
// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class HorseRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:add-horse")
            .transacted() // <1>
            .to("sql:insert into horses(name, age) values (:#name, :#age)") // <2>
            .to("direct:audit")
            .filter(this.header("fail"))
                .rollback("Horse rejected"); // <3>

        this.from("direct:add-horses")
            .transacted()
            .split(this.body()) // <4>
                .to("sql:insert into horses(name) values (:#${body})");

        this.from("direct:audit")
            .transacted("PROPAGATION_REQUIRES_NEW") // <5>
            .setBody(this.simple("Added ${header.name}"))
            .to("sql:insert into audit(message) values (:#${body})");

        this.from("direct:count-horses")
            .transacted("readOnly") // <6>
            .to("sql:select count(*) from horses?outputType=SelectOne");
    }
}
// end::routes[]
