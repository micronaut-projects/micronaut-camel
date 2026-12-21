from jakarta.inject import Singleton
from micronaut.context.annotation import Requires
from org.apache.camel.builder import RouteBuilder
from org.apache.camel.component.ehcache import EhcacheConstants


@Singleton
@Requires(env="docs-ehcache")
class EhcacheRoutes(RouteBuilder):

    def configure(self) -> None:
        # tag::routes[]
        (self.from_("direct:cache-order")
            .setHeader(EhcacheConstants.ACTION, self.constant(EhcacheConstants.ACTION_PUT))
            .setHeader(EhcacheConstants.KEY, self.header("orderId"))
            .to("ehcache:orders"))  # <1>
        # end::routes[]
