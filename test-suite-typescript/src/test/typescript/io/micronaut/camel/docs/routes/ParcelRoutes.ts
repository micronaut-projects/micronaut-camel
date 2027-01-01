// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class ParcelRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:parcel")
            .choice()
                .when(this.header("weight").isGreaterThan(20)) // <1>
                    .setBody(this.constant("freight"))
                .when(this.header("country").in("CH", "NO")) // <2>
                    .setBody(this.simple("customs for ${header.country}")) // <3>
                .otherwise()
                    .setBody(this.constant("post"))
            .end();
    }
}
// end::routes[]
