import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { Property } from "java:io.micronaut.context.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { ProducerTemplate } from "java:org.apache.camel";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@Property({ name: "endpoints.health.details-visible", value: "ANONYMOUS" })
@Property({ name: "camel.health.exposure-level", value: "full" })
@Property({ name: "camel.metrics.enabled", value: "true" })
// the file consumer of the docs.integrations routes is DOWN until its first poll
@Property({ name: "camel.health.initial-state", value: "up" })
export class OperationsTest {

    @Inject @Client("/")
    private readonly client!: HttpClient;

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Inject
    private readonly meterRegistry!: MeterRegistry;

    @Test
    async customHealthChecksAreReported(): Promise<void> {
        const health = JSON.parse((await this.client.retrieve("/health"))!);
        const inventory = health.details.camel.details.inventory;

        Assertions.assertEquals("UP", inventory.status);
        Assertions.assertEquals("main", inventory.warehouse);
    }

    @Test
    @ExecuteOn(TaskExecutors.BLOCKING)
    metricsAreRecordedInTheMicronautRegistry(): void {
        Assertions.assertEquals("Order 42 placed", this.producerTemplate.requestBody("direct:submit-order", "42", String));

        Assertions.assertTrue(this.meterRegistry.get("orders.placed").counter().count() >= 1);
        Assertions.assertNotNull(this.meterRegistry.find("camel.route.policy").tag("routeId", "submit-order").timer());
    }
}
