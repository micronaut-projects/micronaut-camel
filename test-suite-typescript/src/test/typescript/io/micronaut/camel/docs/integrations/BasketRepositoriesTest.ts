import { Property } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Named } from "java:jakarta.inject";
import { CamelContext } from "java:org.apache.camel";
import { AggregationRepository } from "java:org.apache.camel.spi";
import { DefaultExchange } from "java:org.apache.camel.support";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";

@Introspected
export class Item {

    constructor(
        readonly name: string,
        readonly quantity: int) {
    }
}

@MicronautTest
// with micronaut-jackson-databind, the @Introspected types the codec stores are allowed by name
@Property({ name: "micronaut.camel.json.exchange-codec.allowed-types", value: "io.micronaut.camel.docs.integrations.Item" })
@ExecuteOn(TaskExecutors.BLOCKING)
export class BasketRepositoriesTest {

    @Inject
    private readonly camelContext!: CamelContext;

    @Inject @Named("baskets")
    private readonly baskets!: AggregationRepository;

    @Test
    storesExchangesInTheCache(): void {
        const exchange = new DefaultExchange(this.camelContext);
        exchange.getMessage().setBody(new Item("pen", 3));

        this.baskets.add(this.camelContext, "basket-1", exchange);

        Assertions.assertEquals("basket-1", [...this.baskets.getKeys()].join());
        const stored = this.baskets.get(this.camelContext, "basket-1")!.getMessage().getBody(Item);
        Assertions.assertEquals("pen", stored?.name);
        Assertions.assertEquals(3, stored?.quantity);
    }
}
