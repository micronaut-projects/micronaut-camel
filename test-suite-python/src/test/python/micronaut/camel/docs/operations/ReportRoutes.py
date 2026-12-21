from jakarta.inject import Singleton
from micronaut.context.annotation import Requires
from org.apache.camel.builder import RouteBuilder


@Singleton
@Requires(env="docs-cluster")
class ReportRoutes(RouteBuilder):

    def configure(self) -> None:
        # tag::routes[]
        (self.from_("master:reports:timer:reports?period=60000")  # <1>
            .to("direct:report"))
        # end::routes[]
