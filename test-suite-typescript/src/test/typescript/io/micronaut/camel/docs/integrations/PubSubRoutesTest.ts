import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { CamelContext } from "java:org.apache.camel";
import { GooglePubsubEndpoint } from "java:org.apache.camel.component.google.pubsub";
import { Assertions, Test } from "java:org.junit.jupiter.api";

// the routes are not started (see application-docs-pubsub.yml): the subscription is not consumed, but the endpoint
// that the route consumes from is the one of the project of the application
@MicronautTest({ environments: ["docs-pubsub"], startApplication: false })
@ExecuteOn(TaskExecutors.BLOCKING)
export class PubSubRoutesTest {

    @Inject
    private readonly camelContext!: CamelContext;

    @Test
    consumesFromTheSubscriptionOfTheProjectOfTheApplication(): void {
        const endpoint = [...this.camelContext.getRoutes()]
            .map(route => route.getEndpoint())
            .find(it => it instanceof GooglePubsubEndpoint) as GooglePubsubEndpoint;

        Assertions.assertEquals("docs-project", endpoint.getProjectId());
        Assertions.assertEquals("orders-subscription", endpoint.getDestinationName());
    }
}
