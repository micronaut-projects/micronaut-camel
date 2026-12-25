import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class OrderPlaced {

    constructor(readonly item: string) {
    }
}
