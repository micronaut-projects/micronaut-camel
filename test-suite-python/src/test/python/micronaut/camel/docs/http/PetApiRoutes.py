from jakarta.inject import Singleton
from micronaut.context.annotation import Requires
from org.apache.camel.builder import RouteBuilder


@Singleton
@Requires(env="docs-openapi")
class PetApiRoutes(RouteBuilder):

    def configure(self) -> None:
        # tag::api[]
        (self.restConfiguration()
            .contextPath("/api")
            .apiContextPath("/api-doc")  # <1>
            .apiProperty("api.title", "Pet API")
            .apiProperty("api.version", "1.0.0"))
        # end::api[]

        self.rest("/pets").get().to("direct:pets")

        self.from_("direct:pets").setBody(self.constant("[]"))
