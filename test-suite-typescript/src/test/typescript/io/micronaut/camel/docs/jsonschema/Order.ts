// tag::order[]
import { JsonSchema } from "java:io.micronaut.jsonschema";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { NotBlank, Positive } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

@JsonSchema // <1>
@Serdeable // <2>
export class Order {

    constructor(
        @NotBlank readonly id: string, // <3>
        @Positive readonly quantity: int) {
    }
}
// end::order[]
