from jakarta.inject import Singleton
from micronaut.context.annotation import Requires
from org.apache.camel.builder import RouteBuilder


@Singleton
@Requires(env="docs-pubsub")
class PubSubRoutes(RouteBuilder):

    def configure(self) -> None:
        # tag::routes[]
        (self.from_("google-pubsub:{{gcp.project-id}}:orders-subscription")  # <1>
            .to("direct:order"))
        # end::routes[]
