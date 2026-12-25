// tag::consumer[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";
import { Consume } from "java:org.apache.camel";
import { Price } from "./Price";

@Singleton
@OneObject
export class OrderConsumer {

    private readonly prices: Price[] = [];

    @Consume("direct:orders") // <1>
    receive(price: Price): void { // <2>
        this.prices.push(price);
    }

    received(): Price[] {
        return this.prices;
    }
}
// end::consumer[]
