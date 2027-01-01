import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Book } from "./Book";

@MicronautTest
export class HttpTest {

    @Inject @Client("/")
    private readonly client!: HttpClient;

    @Test
    async platformHttpRoutesAreServed(): Promise<void> {
        Assertions.assertEquals("Hello Fred", await this.client.retrieve("/hello/Fred"));
    }

    @Test
    async restServicesBindJson(): Promise<void> {
        const created = await this.client.exchange(
            HttpRequest.POST("/books", '{"isbn":"1617292931","title":"Camel in Action"}')
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .header("X-API-Key", "s3cr3t"));
        Assertions.assertEquals(HttpStatus.CREATED, created?.status());

        const book = await this.client.retrieve(HttpRequest.GET("/books/1617292931"), Book);
        Assertions.assertEquals("1617292931", book?.isbn);
        Assertions.assertEquals("Camel in Action", book?.title);
    }

    @Test
    async serverFiltersApplyToCamelRoutes(): Promise<void> {
        try {
            await this.client.retrieve(
                HttpRequest.POST("/books", '{"isbn":"1","title":"x"}').contentType(MediaType.APPLICATION_JSON_TYPE));
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(HttpStatus.UNAUTHORIZED, (e as HttpClientResponseException).getStatus());
            return;
        }
        Assertions.fail("The request was not rejected");
    }
}
