import { DocsServices } from "java:io.micronaut.camel.testservices";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String, Thread } from "java:java.lang";
import { FluentProducerTemplate, ProducerTemplate } from "java:org.apache.camel";
import { AfterAll, Assertions, Test } from "java:org.junit.jupiter.api";

// the docs-redis environment starts a Redis server and configures Micronaut Redis with it
// (see io.micronaut.camel.testservices.DocsServices)
@MicronautTest({ environments: ["docs-redis"] })
@ExecuteOn(TaskExecutors.BLOCKING)
export class OrderCacheRoutesTest {

    @Inject
    private readonly producer!: FluentProducerTemplate;

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @AfterAll
    static stopRedis(): void {
        DocsServices.stopRedis();
    }

    @Test
    ordersAreCachedAndCounted(): void {
        this.producer.to("direct:cache-order").withHeader("orderId", "1").withBody("2 books").send();

        Assertions.assertEquals("2 books",
            this.producer.to("direct:find-order").withHeader("orderId", "1").request(String));
        Assertions.assertTrue(Number(this.redis("ttl", "order:1")) > 3500);
        const deadline = Date.now() + 10_000;
        while (this.redis("get", "orders:count") === null && Date.now() < deadline) {
            Thread.sleep(20);
        }
        Assertions.assertEquals("1", this.redis("get", "orders:count"));
    }

    private redis(command: string, key: string): string | null {
        return this.producerTemplate.requestBody(`micronaut-redis:${command}?key=${key}`, null, String);
    }
}
