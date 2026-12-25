// tag::repository[]
import { Factory } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { JdbcMessageIdRepository } from "java:org.apache.camel.processor.idempotent.jdbc";
import { DataSourceTransactionManager } from "java:org.springframework.jdbc.datasource";
import { TransactionTemplate } from "java:org.springframework.transaction.support";

@Factory
export class ProcessedOrders {

    @Singleton
    @Named("processedOrders")
    processedOrders(transactionManager: DataSourceTransactionManager): JdbcMessageIdRepository { // <1>
        return new JdbcMessageIdRepository(
            transactionManager.getDataSource(), // <2>
            new TransactionTemplate(transactionManager), // <3>
            "orders"
        );
    }
}
// end::repository[]
