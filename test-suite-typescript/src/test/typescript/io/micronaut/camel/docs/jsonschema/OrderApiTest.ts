import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest({ environments: ["docs-jsonschema-api"] })
export class OrderApiTest {

    @Inject @Client("/")
    private readonly client!: HttpClient;

    @Test
    async theOrderComponentIsTheGeneratedSchema(): Promise<void> {
        const document = (await this.client.retrieve("/api-doc"))!.replaceAll(" ", "");

        Assertions.assertTrue(document.includes('"Order":{'), document);
        // the exclusive minimum of @Positive, which the schema of Camel leaves out
        Assertions.assertTrue(document.includes('"exclusiveMinimum":true'), document);
    }
}
