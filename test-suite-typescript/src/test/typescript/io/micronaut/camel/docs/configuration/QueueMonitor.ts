// tag::bean[]
import { RequiresCamelSeda } from "java:io.micronaut.camel.requires";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { CamelContext } from "java:org.apache.camel";
import { SedaComponent } from "java:org.apache.camel.component.seda";

@Singleton
@RequiresCamelSeda // <1>
export class QueueMonitor {

    constructor(private readonly camelContext: CamelContext) {
    }

    queueSize(): int {
        return this.camelContext.getComponent("seda", SedaComponent).getQueueSize(); // <2>
    }
}
// end::bean[]
