import { Property } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Named } from "java:jakarta.inject";
import { CamelContext } from "java:org.apache.camel";
import { JdbcAggregationRepository } from "java:org.apache.camel.processor.aggregate.jdbc";
import { DefaultExchange } from "java:org.apache.camel.support";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";

@Introspected
export class Line {

    constructor(
        readonly item: string,
        readonly quantity: int) {
    }
}

@MicronautTest({ transactional: false })
// with micronaut-jackson-databind, the @Introspected types the codec stores are allowed by name
@Property({ name: "micronaut.camel.json.exchange-codec.allowed-types", value: "io.micronaut.camel.docs.transactions.Line" })
@ExecuteOn(TaskExecutors.BLOCKING)
export class OrderAggregationsTest {

    @Inject
    private readonly camelContext!: CamelContext;

    @Inject @Named("orderAggregations")
    private readonly repository!: JdbcAggregationRepository;

    @Test
    storesExchangesAsJson(): void {
        // started by Camel when a route uses it
        this.camelContext.addService(this.repository);
        const exchange = new DefaultExchange(this.camelContext);
        exchange.getMessage().setBody(new Line("book", 2));
        exchange.getMessage().setHeader("customer", "Fred");

        this.repository.add(this.camelContext, "basket-1", exchange);

        const stored = this.repository.get(this.camelContext, "basket-1");
        const line = stored.getMessage().getBody(Line);
        Assertions.assertEquals("book", line?.item);
        Assertions.assertEquals(2, line?.quantity);
        Assertions.assertEquals("Fred", stored.getMessage().getHeader("customer"));
        this.repository.remove(this.camelContext, "basket-1", stored);
        this.repository.confirm(this.camelContext, stored.getExchangeId());
    }
}
