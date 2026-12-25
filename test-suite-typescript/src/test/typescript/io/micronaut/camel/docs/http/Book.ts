// tag::book[]
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Book {

    constructor(
        readonly isbn: string,
        readonly title: string) {
    }
}
// end::book[]
