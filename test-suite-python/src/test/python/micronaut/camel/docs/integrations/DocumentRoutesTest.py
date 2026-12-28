from typing import Annotated

from io.micronaut.camel.objectstorage import ObjectStorageConstants
from jakarta.inject import Inject
from java.lang import String
from java.util import UUID
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.apache.camel import FluentProducerTemplate
from org.junit.jupiter.api import Test


@MicronautTest
class DocumentRoutesTest:

    producer: Annotated[FluentProducerTemplate, Inject]

    @Test
    def documents_are_stored_and_read(self) -> None:
        # a new key, as the storage keeps the documents of earlier runs
        key = f"invoice-{UUID.randomUUID()}.txt"

        upload = (self.producer.to("direct:archive-document")
            .withHeader(ObjectStorageConstants.KEY, key)
            .withBody("Invoice 1")
            .send())

        assert upload.getException() is None
        assert (self.producer.to("direct:read-document")
            .withHeader(ObjectStorageConstants.KEY, key)
            .request(String)) == "Invoice 1"
