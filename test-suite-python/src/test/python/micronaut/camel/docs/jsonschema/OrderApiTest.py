from typing import Annotated

from jakarta.inject import Inject
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest(environments=["docs-jsonschema-api"])
class OrderApiTest:

    client: Annotated[HttpClient, Inject, Client("/")]

    @Test
    def the_order_component_is_the_generated_schema(self) -> None:
        document = self.client.toBlocking().retrieve("/api-doc").replace(" ", "")

        assert '"Order":{' in document, document
        # the exclusive minimum of @Positive, which the schema of Camel leaves out
        assert '"exclusiveMinimum":true' in document, document
