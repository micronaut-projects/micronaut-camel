import threading
from typing import Annotated

from jakarta.inject import Inject, Singleton
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.apache.camel import Consume, EndpointInject, ProducerTemplate
from org.junit.jupiter.api import Test


# The predicate is a Camel expression, which Micronaut does not resolve as a property placeholder
@Singleton
class LargeOrderConsumer:

    def __init__(self):
        self._lock = threading.Lock()
        self._received: list[str] = []

    @Consume("direct:order-sizes", predicate="${body} == 'large'")
    def receive(self, size: str) -> None:
        with self._lock:
            self._received.append(size)

    def received(self) -> list[str]:
        with self._lock:
            return list(self._received)


@MicronautTest
class ConsumePredicateTest:

    sizes: Annotated[ProducerTemplate, EndpointInject("direct:order-sizes")]
    consumer: Annotated[LargeOrderConsumer, Inject]

    @Test
    def only_the_messages_that_match_the_predicate_reach_the_method(self) -> None:
        self.sizes.sendBody("small")
        self.sizes.sendBody("large")

        assert self.consumer.received() == ["large"]
