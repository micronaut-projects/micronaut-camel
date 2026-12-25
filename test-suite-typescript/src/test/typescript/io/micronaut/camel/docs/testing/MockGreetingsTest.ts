// tag::test[]
import { MockEndpoints } from "java:io.micronaut.camel.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { CamelContext, ProducerTemplate } from "java:org.apache.camel";
import { MockEndpoint } from "java:org.apache.camel.component.mock";
import { Test } from "java:org.junit.jupiter.api";

@MicronautTest
@MockEndpoints("log:*") // <1>
@ExecuteOn(TaskExecutors.BLOCKING)
export class MockGreetingsTest {

    @Inject
    private readonly camelContext!: CamelContext;

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Test
    greetingsAreLogged(): void {
        const greetings = this.camelContext.getEndpoint("mock:log:greetings", MockEndpoint); // <2>
        greetings.expectedBodiesReceived("Hello Fred");

        this.producerTemplate.sendBody("direct:greet", "Fred");

        greetings.assertIsSatisfied();
    }
}
// end::test[]
