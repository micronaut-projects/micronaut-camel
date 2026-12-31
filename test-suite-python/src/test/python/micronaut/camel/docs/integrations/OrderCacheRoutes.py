# tag::routes[]
from jakarta.inject import Singleton
from micronaut.context.annotation import Requires
from org.apache.camel.builder import RouteBuilder


@Singleton
@Requires(property="redis.uri")
class OrderCacheRoutes(RouteBuilder):

    def configure(self) -> None:
        (self.from_("direct:cache-order")
            .setHeader("CamelRedis.Key", self.simple("order:${header.orderId}"))
            .setHeader("CamelRedis.Timeout", self.constant(3600))
            .to("micronaut-redis:setex")  # <1>
            .to("micronaut-redis:publish?channels=orders"))  # <2>

        (self.from_("direct:find-order")
            .setHeader("CamelRedis.Key", self.simple("order:${header.orderId}"))
            .to("micronaut-redis:get"))  # <3>

        (self.from_("micronaut-redis:subscribe?channels=orders")  # <4>
            .to("micronaut-redis:incr?key=orders:count"))  # <5>
# end::routes[]
