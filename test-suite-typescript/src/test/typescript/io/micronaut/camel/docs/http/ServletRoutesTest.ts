import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { CamelContext } from "java:org.apache.camel";
import { ServletEndpoint } from "java:org.apache.camel.component.servlet";
import { Assertions, Test } from "java:org.junit.jupiter.api";

// the routes need a servlet container of Micronaut Servlet to be served, which the Netty server of the test suite
// is not: the servlet module tests the serving, this test the endpoints that the routes consume from
@MicronautTest({ environments: ["docs-servlet"], startApplication: false })
@ExecuteOn(TaskExecutors.BLOCKING)
export class ServletRoutesTest {

    @Inject
    private readonly camelContext!: CamelContext;

    @Test
    theRoutesAndTheRestServicesConsumeFromServletEndpoints(): void {
        // the consumers of the REST services are servlet endpoints too
        const paths = [...this.camelContext.getEndpoints()]
            .filter(endpoint => endpoint instanceof ServletEndpoint)
            .map(endpoint => (endpoint as ServletEndpoint).getPath());

        Assertions.assertTrue(paths.includes("/hello") && paths.includes("/orders"), paths.join());
        Assertions.assertEquals("servlet", this.camelContext.getRestConfiguration()?.getComponent());
    }
}
