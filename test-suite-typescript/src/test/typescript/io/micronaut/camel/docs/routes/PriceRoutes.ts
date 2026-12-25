// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";
import { PriceService } from "./PriceService";

@Singleton
export class PriceRoutes extends RouteBuilder {

    constructor(private readonly priceService: PriceService) { // <1>
        super();
    }

    configure(): void {
        this.from("direct:price")
            .bean(this.priceService, "priceOf"); // <2>
    }
}
// end::routes[]
