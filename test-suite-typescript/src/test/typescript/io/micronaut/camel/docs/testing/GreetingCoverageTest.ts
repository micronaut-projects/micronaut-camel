// tag::test[]
import { EnableRouteCoverage } from "java:io.micronaut.camel.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { ProducerTemplate } from "java:org.apache.camel";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@EnableRouteCoverage // <1>
@ExecuteOn(TaskExecutors.BLOCKING)
export class GreetingCoverageTest {

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Test
    greets(): void {
        Assertions.assertEquals("Hello Fred", this.producerTemplate.requestBody("direct:greet", "Fred", String)); // <2>
    }
}
// end::test[]
