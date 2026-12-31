from micronaut.context.annotation import Requires
# tag::routes[]
from jakarta.inject import Singleton
from org.apache.camel.builder import RouteBuilder


@Singleton
# end::routes[]
@Requires(property="spec.name", value="RabbitmqMessagingTest")
# tag::routes[]
class ShippingRoutes(RouteBuilder):

    def configure(self) -> None:
        (self.from_("direct:dispatch-order")
            .to("micronaut-rabbitmq:orders?routingKey=placed"))  # <1>

        (self.from_("micronaut-rabbitmq:orders?queues=shipping&routingKey=placed&autoDeclare=true")  # <2>
            .to("seda:shipping"))
# end::routes[]
