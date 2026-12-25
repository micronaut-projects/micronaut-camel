// tag::bean[]
import { ReflectiveAccess } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
@ReflectiveAccess
export class PriceService {

    priceOf(item: string): int {
        return item.length * 10;
    }
}
// end::bean[]
