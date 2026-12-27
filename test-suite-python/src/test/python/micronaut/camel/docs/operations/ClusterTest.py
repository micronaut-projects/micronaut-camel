from typing import Annotated

from jakarta.inject import Inject, Singleton
from micronaut.context.annotation import Requires
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.apache.camel import CamelContext
from org.apache.camel.builder import RouteBuilder
from org.apache.camel.cluster import CamelClusterService
from org.apache.camel.component.file.cluster import FileLockClusterService
from org.apache.camel.component.mock import MockEndpoint
from org.junit.jupiter.api import Test


@Singleton
@Requires(env="docs-cluster")
class ReportSink(RouteBuilder):

    def configure(self) -> None:
        self.from_("direct:report").to("mock:report")


# the lock files are in a new directory of the build (see application-docs-cluster.yml)
@MicronautTest(environments=["docs-cluster"], startApplication=False)
class ClusterTest:

    camel_context: Annotated[CamelContext, Inject]

    @Test
    def the_leader_consumes_from_the_timer(self) -> None:
        assert isinstance(self.camel_context.hasService(CamelClusterService), FileLockClusterService)

        reports = self.camel_context.getEndpoint("mock:report", MockEndpoint)
        reports.expectedMinimumMessageCount(1)
        # the only instance acquires the leadership once the cluster service has started
        reports.setResultWaitTime(30000)
        reports.assertIsSatisfied()
