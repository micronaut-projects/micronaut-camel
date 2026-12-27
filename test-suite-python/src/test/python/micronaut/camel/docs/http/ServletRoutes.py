from jakarta.inject import Singleton
from micronaut.context.annotation import Requires
from org.apache.camel.builder import RouteBuilder


@Singleton
@Requires(env="docs-servlet")
class ServletRoutes(RouteBuilder):

    def configure(self) -> None:
        # tag::routes[]
        (self.from_("servlet:hello")  # <1>
            .setBody(self.simple("Hello ${header.name}")))

        self.restConfiguration().component("servlet")  # <2>
        self.rest("/orders").post().to("direct:order")
        # end::routes[]

        self.from_("direct:order").setBody(self.constant("accepted"))
