// tag::ticket[]
import { Introspected } from "java:io.micronaut.core.annotation";
import { Email, NotBlank } from "java:jakarta.validation.constraints";

@Introspected // <1>
export class Ticket {

    constructor(
        @NotBlank readonly title: string,
        @Email readonly reporter: string) {
    }
}
// end::ticket[]
