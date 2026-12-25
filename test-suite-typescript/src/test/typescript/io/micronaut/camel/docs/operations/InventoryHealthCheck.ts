// tag::check[]
import { Singleton } from "java:jakarta.inject";
import { HealthCheckResultBuilder } from "java:org.apache.camel.health";
import { AbstractHealthCheck } from "java:org.apache.camel.impl.health";

@Singleton // <1>
export class InventoryHealthCheck extends AbstractHealthCheck {

    constructor() {
        super("shop", "inventory"); // <2>
    }

    protected doCall(builder: HealthCheckResultBuilder, options?: any): any {
        builder.detail("warehouse", "main"); // <3>
        builder.up();
    }
}
// end::check[]
