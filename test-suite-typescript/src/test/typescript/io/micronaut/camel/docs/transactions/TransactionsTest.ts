import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Integer, String } from "java:java.lang";
import { List } from "java:java.util";
import { CamelExecutionException, ProducerTemplate } from "java:org.apache.camel";
import { Assertions, BeforeEach, Test } from "java:org.junit.jupiter.api";
import { JdbcTemplate } from "java:org.springframework.jdbc.core";

@MicronautTest({ transactional: false })
@ExecuteOn(TaskExecutors.BLOCKING)
export class TransactionsTest {

    @Inject
    private readonly producerTemplate!: ProducerTemplate;

    @Inject
    private readonly jdbcTemplate!: JdbcTemplate;

    @BeforeEach
    cleanUp(): void {
        this.jdbcTemplate.update("delete from horses");
        this.jdbcTemplate.update("delete from audit");
        this.jdbcTemplate.update("delete from orders");
        this.jdbcTemplate.update("delete from CAMEL_MESSAGEPROCESSED");
    }

    @Test
    successfulRouteCommits(): void {
        this.producerTemplate.sendBodyAndHeaders("direct:add-horse", null, { name: "Varenne", age: 8 });

        Assertions.assertEquals("Varenne", this.horses());
        Assertions.assertEquals("Added Varenne", this.names("audit"));
        Assertions.assertEquals(1, this.producerTemplate.requestBody("direct:count-horses", null, Integer));
    }

    @Test
    rollbackKeepsTheNewTransaction(): void {
        Assertions.assertThrows(CamelExecutionException, () => this.producerTemplate.sendBodyAndHeaders(
            "direct:add-horse", null, { name: "Seabiscuit", age: 9, fail: true }));

        Assertions.assertEquals("", this.horses());
        Assertions.assertEquals("Added Seabiscuit", this.names("audit"));
    }

    @Test
    failingSplitRollsBackEverything(): void {
        Assertions.assertThrows(CamelExecutionException,
            () => this.producerTemplate.sendBody("direct:add-horses", List.of("Varenne", "Varenne")));

        Assertions.assertEquals("", this.horses());
    }

    @Test
    failedOrdersAreNotRememberedAsProcessed(): void {
        Assertions.assertThrows(CamelExecutionException, () => this.producerTemplate.sendBodyAndHeaders(
            "direct:order", null, { orderId: "A1", fail: true }));
        Assertions.assertEquals("", this.names("orders"));

        this.producerTemplate.sendBodyAndHeader("direct:order", null, "orderId", "A1");
        this.producerTemplate.sendBodyAndHeader("direct:order", null, "orderId", "A1");

        Assertions.assertEquals("A1", this.names("orders"));
    }

    private horses(): string {
        return [...this.jdbcTemplate.queryForList("select name from horses", String)].join();
    }

    private names(table: string): string {
        return [...this.jdbcTemplate.queryForList("select * from " + table, String)].join();
    }
}
