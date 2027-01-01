import { Requires } from "java:io.micronaut.context.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Integer } from "java:java.lang";
import { ProducerTemplate } from "java:org.apache.camel";
import { RouteBuilder } from "java:org.apache.camel.builder";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { PriceService } from "./PriceService";

@MicronautTest({ environments: ["docs-native"], startApplication: false })
@ExecuteOn(TaskExecutors.BLOCKING)
export class PriceServiceTest {

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Test
    aRouteCallsTheBean(): void {
        Assertions.assertEquals(50, this.producerTemplate.requestBody("direct:price-of", "chair", Integer));
    }
}

@Singleton
@Requires({ env: "docs-native" })
export class PriceRoutes extends RouteBuilder {

    configure(): void {
        this.from("direct:price-of")
            .bean(PriceService, "priceOf");
    }
}
