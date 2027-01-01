import { ObjectStorageConstants } from "java:io.micronaut.camel.objectstorage";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { UUID } from "java:java.util";
import { FluentProducerTemplate } from "java:org.apache.camel";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class DocumentRoutesTest {

    @Inject
    private readonly producer!: FluentProducerTemplate;

    @Test
    documentsAreStoredAndRead(): void {
        // a new key, as the storage keeps the documents of earlier runs
        const key = `invoice-${UUID.randomUUID()}.txt`;

        const upload = this.producer.to("direct:archive-document")
            .withHeader(ObjectStorageConstants.KEY, key)
            .withBody("Invoice 1")
            .send();

        Assertions.assertNull(upload.getException());
        Assertions.assertEquals("Invoice 1", this.producer.to("direct:read-document")
            .withHeader(ObjectStorageConstants.KEY, key)
            .request(String));
    }
}
