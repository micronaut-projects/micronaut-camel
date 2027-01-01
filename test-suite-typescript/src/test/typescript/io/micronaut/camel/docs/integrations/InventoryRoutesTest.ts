import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Integer } from "java:java.lang";
import { FluentProducerTemplate } from "java:org.apache.camel";
import { Assertions, Test } from "java:org.junit.jupiter.api";

// the docs-inventory environment runs the server on a free port, which is that of the inventory service: the
// InventoryController of this application (see io.micronaut.camel.testservices.DocsServices)
@MicronautTest({ environments: ["docs-inventory"] })
@ExecuteOn(TaskExecutors.BLOCKING)
export class InventoryRoutesTest {

    @Inject
    private readonly producer!: FluentProducerTemplate;

    @Test
    stockIsCheckedWithTheInventoryService(): void {
        Assertions.assertEquals(12, this.producer.to("direct:check-stock").withHeader("item", "book").request(Integer));
    }
}
