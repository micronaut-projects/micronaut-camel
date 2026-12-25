import { Requires } from "java:io.micronaut.context.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { CamelContext } from "java:org.apache.camel";
import { RouteBuilder } from "java:org.apache.camel.builder";
import { CamelClusterService } from "java:org.apache.camel.cluster";
import { FileLockClusterService } from "java:org.apache.camel.component.file.cluster";
import { MockEndpoint } from "java:org.apache.camel.component.mock";
import { Assertions, Test } from "java:org.junit.jupiter.api";

// the lock files are in a new temporary directory (see application-docs-cluster.yml)
@MicronautTest({ environments: ["docs-cluster"], startApplication: false })
@ExecuteOn(TaskExecutors.BLOCKING)
export class ClusterTest {

    @Inject
    private readonly camelContext!: CamelContext;

    @Test
    theLeaderConsumesFromTheTimer(): void {
        Assertions.assertTrue(this.camelContext.hasService(CamelClusterService) instanceof FileLockClusterService);

        const reports = this.camelContext.getEndpoint("mock:report", MockEndpoint);
        reports.expectedMinimumMessageCount(1);
        // the only instance acquires the leadership once the cluster service has started
        reports.setResultWaitTime(30_000);
        reports.assertIsSatisfied();
    }
}

@Singleton
@Requires({ env: "docs-cluster" })
export class ReportSink extends RouteBuilder {

    configure(): void {
        this.from("direct:report").to("mock:report");
    }
}
