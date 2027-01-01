// tag::routes[]
import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
@Requires({ property: "redis.uri" })
export class OrderCacheRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:cache-order")
            .setHeader("CamelRedis.Key", this.simple("order:${header.orderId}"))
            .setHeader("CamelRedis.Timeout", this.constant(3600))
            .to("micronaut-redis:setex") // <1>
            .to("micronaut-redis:publish?channels=orders"); // <2>

        this.from("direct:find-order")
            .setHeader("CamelRedis.Key", this.simple("order:${header.orderId}"))
            .to("micronaut-redis:get"); // <3>

        this.from("micronaut-redis:subscribe?channels=orders") // <4>
            .to("micronaut-redis:incr?key=orders:count"); // <5>
    }
}
// end::routes[]
