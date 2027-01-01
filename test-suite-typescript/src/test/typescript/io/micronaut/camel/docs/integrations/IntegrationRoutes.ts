// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class IntegrationRoutes extends RouteBuilder {

    configure(): void {
        this.from("file:{{shop.inbox:build/tmp/docs-inbox}}?scheduler=micronaut&scheduler.cron=0/1+*+*+*+*+*") // <1>
            .convertBodyTo(String)
            .to("direct:import");

        this.from("direct:import")
            .idempotentConsumer(this.body()).idempotentRepository("imports") // <2>
            .to("mock:imported");

        this.from("direct:order-json")
            .marshal().custom("micronaut-json"); // <3>
    }
}
// end::routes[]
