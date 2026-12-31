import time
from typing import Annotated

from io.micronaut.camel.testservices import DocsServices
from jakarta.inject import Inject
from java.lang import String
from micronaut.context import ApplicationContext
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.apache.camel import ProducerTemplate
from org.junit.jupiter.api import AfterAll, Test, TestInstance
from org.testcontainers.junit.jupiter import Testcontainers


# the docs-redis environment starts a Redis server and configures Micronaut Redis with it
# (see io.micronaut.camel.testservices.DocsServices)
@MicronautTest(environments=["docs-redis"])
@Testcontainers(disabledWithoutDocker=True)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrderCacheRoutesTest:

    application_context: Annotated[ApplicationContext, Inject]
    producer_template: Annotated[ProducerTemplate, Inject]

    @AfterAll
    def stop_redis(self) -> None:
        self.application_context.stop()
        DocsServices.stopRedis()

    @Test
    def orders_are_cached_and_counted(self) -> None:
        self.producer_template.sendBodyAndHeader("direct:cache-order", "2 books", "orderId", "1")

        assert self.producer_template.requestBodyAndHeader("direct:find-order", None, "orderId", "1", String) == "2 books"
        assert self.redis("ttl", "order:1") > 3500
        deadline = time.monotonic() + 10
        while self.redis("get", "orders:count") is None and time.monotonic() < deadline:
            time.sleep(0.02)
        assert self.redis("get", "orders:count") == "1"

    def redis(self, command: str, key: str) -> object:
        return self.producer_template.requestBody(f"micronaut-redis:{command}?key={key}", None)
