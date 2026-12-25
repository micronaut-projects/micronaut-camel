// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class GreetingCacheRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:remember-greeting")
            .setHeader("CamelRedis.Key", this.simple("greeting:${header.name}"))
            .setHeader("CamelRedis.Value", this.body())
            .to("spring-redis://localhost:6379?command=SET"); // <1>

        this.from("direct:recall-greeting")
            .setHeader("CamelRedis.Key", this.simple("greeting:${header.name}"))
            .to("spring-redis://localhost:6379?command=GET"); // <2>
    }
}
// end::routes[]
