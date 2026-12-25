import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { ProducerTemplate } from "java:org.apache.camel";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class ParcelRoutesTest {

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Test
    routesParcels(): void {
        Assertions.assertEquals("freight", this.ship(30, "CH"));
        Assertions.assertEquals("customs for NO", this.ship(2, "NO"));
        Assertions.assertEquals("post", this.ship(2, "FR"));
    }

    private ship(weight: number, country: string): string | null {
        return this.producerTemplate.requestBodyAndHeaders(
            "direct:parcel", "parcel", { weight, country }, String);
    }
}
