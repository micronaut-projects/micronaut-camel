import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
export class Price {

    constructor(
        readonly item: string,
        readonly amount: int) {
    }
}
