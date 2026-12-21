from jakarta.inject import Singleton
from micronaut.camel.docs.jsonschema.Order import Order
from micronaut.context.annotation import Requires
from org.apache.camel.builder import RouteBuilder


@Singleton
@Requires(env="docs-jsonschema-api")
class OrderApiRoutes(RouteBuilder):

    def configure(self) -> None:
        self.restConfiguration().apiContextPath("/api-doc")

        # tag::api[]
        (self.rest("/orders")
            .post().type(Order).outType(Order)  # <1>
            .to("direct:order"))
        # end::api[]

        self.from_("direct:order").log("${body}")
