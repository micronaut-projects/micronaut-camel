// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { LambdaRouteBuilder, RouteBuilder } from "java:org.apache.camel.builder";
import { EndpointRouteBuilder, LambdaEndpointRouteBuilder } from "java:org.apache.camel.builder.endpoint";

@Singleton
export class ShippingRoutes implements LambdaRouteBuilder { // <1>

    accept(rb: RouteBuilder): void {
        rb.from("direct:ship").setBody(rb.simple("shipped ${body}"));
    }
}

@Singleton
export class TrackingRoutes implements LambdaEndpointRouteBuilder { // <2>

    accept(rb: EndpointRouteBuilder): void {
        rb.from(rb.direct("track")).setBody(rb.simple("tracking ${body}"));
    }
}
// end::routes[]
