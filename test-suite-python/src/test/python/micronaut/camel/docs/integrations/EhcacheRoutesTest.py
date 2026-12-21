from typing import Annotated

from jakarta.inject import Inject, Singleton
from micronaut.cache.annotation import Cacheable
from micronaut.context.annotation import Requires
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.apache.camel import ProducerTemplate
from org.junit.jupiter.api import Test


@Singleton
@Requires(env="docs-ehcache")
class OrderLookup:

    @Cacheable("orders")
    def find(self, order_id: str) -> str:
        return "not cached"


@MicronautTest(environments=["docs-ehcache"], startApplication=False)
class EhcacheRoutesTest:

    producer: Annotated[ProducerTemplate, Inject]
    orders: Annotated[OrderLookup, Inject]

    @Test
    def stores_the_body_in_the_cache_that_a_cacheable_method_reads(self) -> None:
        self.producer.sendBodyAndHeader("direct:cache-order", "two lamps", "orderId", "order-7")

        assert self.orders.find("order-7") == "two lamps"
