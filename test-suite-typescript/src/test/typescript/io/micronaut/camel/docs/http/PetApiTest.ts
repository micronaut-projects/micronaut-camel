import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest({ environments: ["docs-openapi"] })
export class PetApiTest {

    @Inject @Client("/")
    private readonly client!: HttpClient;

    @Test
    async servesTheOpenApiDocumentBelowTheContextPath(): Promise<void> {
        const document = (await this.client.retrieve("/api/api-doc"))!.replaceAll(" ", "");

        Assertions.assertTrue(document.includes('"title":"PetAPI"'), document);
        Assertions.assertTrue(document.includes("/pets"), document);
    }
}
