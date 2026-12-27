from jakarta.inject import Singleton
from micronaut.context.annotation import Requires
from org.apache.camel.builder import RouteBuilder


@Singleton
@Requires(env="docs-hazelcast")
class HazelcastRoutes(RouteBuilder):

    def configure(self) -> None:
        # tag::routes[]
        (self.from_("direct:status")
            .to("hazelcast-map:orders?operation=put"))  # <1>
        # end::routes[]
