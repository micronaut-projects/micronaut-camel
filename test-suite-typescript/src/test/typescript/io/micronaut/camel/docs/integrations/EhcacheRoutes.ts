import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";
import { EhcacheConstants } from "java:org.apache.camel.component.ehcache";

@Singleton
@Requires({ env: "docs-ehcache" })
export class EhcacheRoutes extends RouteBuilder {

    configure(): void {
        // tag::routes[]
        this.from("direct:cache-order")
            .setHeader(EhcacheConstants.ACTION, this.constant(EhcacheConstants.ACTION_PUT))
            .setHeader(EhcacheConstants.KEY, this.header("orderId"))
            .to("ehcache:orders"); // <1>
        // end::routes[]
    }
}
