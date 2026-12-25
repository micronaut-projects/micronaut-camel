import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Integer, String } from "java:java.lang";
import { ProducerTemplate } from "java:org.apache.camel";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class RoutesTest {

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Test
    routeBuilderBeansCanInjectBeans(): void {
        Assertions.assertEquals(40, this.producerTemplate.requestBody("direct:price", "book", Integer));
    }

    @Test
    lambdaRouteBuildersAreCollected(): void {
        Assertions.assertEquals("shipped book", this.producerTemplate.requestBody("direct:ship", "book", String));
        Assertions.assertEquals("tracking book", this.producerTemplate.requestBody("direct:track", "book", String));
    }
}
