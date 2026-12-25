import { Cacheable } from "java:io.micronaut.cache.annotation";
import { Requires } from "java:io.micronaut.context.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { ProducerTemplate } from "java:org.apache.camel";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Singleton
@Requires({ env: "docs-ehcache" })
export class OrderLookup {

    @Cacheable("orders")
    find(orderId: string): string {
        return "not cached";
    }
}

@MicronautTest({ environments: ["docs-ehcache"], startApplication: false })
@ExecuteOn(TaskExecutors.BLOCKING)
export class EhcacheRoutesTest {

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Inject
    private readonly orders!: OrderLookup;

    @Test
    storesTheBodyInTheCacheThatACacheableMethodReads(): void {
        this.producerTemplate.sendBodyAndHeader("direct:cache-order", "two lamps", "orderId", "order-7");

        Assertions.assertEquals("two lamps", this.orders.find("order-7"));
    }
}
