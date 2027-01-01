// tag::test[]
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { ProducerTemplate } from "java:org.apache.camel";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class GreetingRoutesTest {

    @Inject
    private readonly producerTemplate!: ProducerTemplate; // <1>

    @Test
    greets(): void {
        const greeting = this.producerTemplate.requestBody("direct:greet", "Fred", String);

        Assertions.assertEquals("Hello Fred", greeting);
    }
}
// end::test[]
