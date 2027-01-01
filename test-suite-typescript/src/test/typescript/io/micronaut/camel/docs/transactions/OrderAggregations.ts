// tag::repository[]
import { JsonJdbcCamelCodec } from "java:io.micronaut.camel.sql";
import { Factory } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { JdbcAggregationRepository } from "java:org.apache.camel.processor.aggregate.jdbc";
import { DataSourceTransactionManager } from "java:org.springframework.jdbc.datasource";

@Factory
export class OrderAggregations {

    @Singleton
    @Named("orderAggregations")
    orderAggregations(
        transactionManager: DataSourceTransactionManager,
        codec: JsonJdbcCamelCodec): JdbcAggregationRepository { // <1>
        const repository = new JdbcAggregationRepository(
            transactionManager, "aggregation", transactionManager.getDataSource());
        repository.setJdbcCamelCodec(codec); // <2>
        return repository;
    }
}
// end::repository[]
