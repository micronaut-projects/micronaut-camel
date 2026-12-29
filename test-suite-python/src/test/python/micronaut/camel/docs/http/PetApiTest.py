import json
from typing import Annotated

from jakarta.inject import Inject
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest(environments=["docs-openapi"])
class PetApiTest:

    client: Annotated[HttpClient, Inject, Client("/")]

    @Test
    def serves_the_open_api_document_below_the_context_path(self) -> None:
        document = json.loads(self.client.toBlocking().retrieve("/api/api-doc"))

        assert document["info"]["title"] == "Pet API", document
        assert "/pets" in document["paths"], document
