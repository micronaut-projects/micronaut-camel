import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { Files, Path } from "java:java.nio.file";
import { Map } from "java:java.util";
import { CamelContext, ProducerTemplate } from "java:org.apache.camel";
import { MockEndpoint } from "java:org.apache.camel.component.mock";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class IntegrationRoutesTest {

    @Inject
    private readonly camelContext!: CamelContext;

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Test
    filesAreImportedOnce(): void {
        const imported = this.camelContext.getEndpoint("mock:imported", MockEndpoint);
        imported.expectedBodiesReceived("order-1");

        const inbox = Files.createDirectories(Path.of("build/tmp/docs-inbox"));
        Files.writeString(inbox.resolve("a.txt"), "order-1");
        imported.assertIsSatisfied();

        this.producerTemplate.sendBody("direct:import", "order-1");
        imported.assertIsSatisfied();
    }

    @Test
    ordersAreWrittenAsJson(): void {
        Assertions.assertEquals('{"item":"book"}',
            this.producerTemplate.requestBody("direct:order-json", Map.of("item", "book"), String));
    }
}
