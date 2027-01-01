// tag::checkout[]
import { Inject, Singleton } from "java:jakarta.inject";
import { Produce } from "java:org.apache.camel";
import type { OrderSender } from "./OrderSender";

@Singleton
export class Checkout {

    @Inject @Produce("direct:orders") // <1>
    private readonly orders!: OrderSender;

    checkout(item: string): void {
        this.orders.send(item); // <2>
    }
}
// end::checkout[]
