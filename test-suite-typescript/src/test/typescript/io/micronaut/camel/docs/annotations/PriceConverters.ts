// tag::converters[]
import { Singleton } from "java:jakarta.inject";
import { Integer } from "java:java.lang";
import { Converter } from "java:org.apache.camel";
import { Price } from "./Price";

@Singleton
@Converter // <1>
export class PriceConverters {

    @Converter
    toPrice(value: string): Price { // <2>
        const [item, amount] = value.split("=");
        return new Price(item, Integer.parseInt(amount));
    }
}
// end::converters[]
