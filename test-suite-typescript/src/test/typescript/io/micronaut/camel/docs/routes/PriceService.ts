// tag::service[]
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class PriceService {

    priceOf(item: string): int {
        return item.length * 10;
    }
}
// end::service[]
