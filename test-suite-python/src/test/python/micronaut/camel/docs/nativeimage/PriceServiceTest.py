from typing import Annotated

from java.lang import Integer
from jakarta.inject import Inject, Singleton
from micronaut.camel.docs.nativeimage.PriceService import PriceService
from micronaut.context.annotation import Requires
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.apache.camel import ProducerTemplate
from org.apache.camel.builder import RouteBuilder
from org.junit.jupiter.api import Test


@Singleton
@Requires(env="docs-native")
class PriceRoutes(RouteBuilder):

    def configure(self) -> None:
        self.from_("direct:price-of").bean(PriceService, "priceOf")


@MicronautTest(environments=["docs-native"], startApplication=False)
class PriceServiceTest:

    producer: Annotated[ProducerTemplate, Inject]

    @Test
    def a_route_calls_the_bean(self) -> None:
        assert self.producer.requestBody("direct:price-of", "chair", Integer) == 50
