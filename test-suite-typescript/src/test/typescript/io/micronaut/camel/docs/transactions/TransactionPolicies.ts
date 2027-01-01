// tag::policy[]
import { MicronautTransactionPolicy } from "java:io.micronaut.camel.transaction";
import { Factory } from "java:io.micronaut.context.annotation";
import { TransactionOperations } from "java:io.micronaut.transaction";
import { DefaultTransactionDefinition } from "java:io.micronaut.transaction.support";
import { Named, Singleton } from "java:jakarta.inject";
import { Duration } from "java:java.time";

@Factory
export class TransactionPolicies {

    @Singleton
    @Named("readOnly") // <1>
    readOnly(transactionOperations: TransactionOperations<any>): MicronautTransactionPolicy {
        const definition = new DefaultTransactionDefinition();
        definition.setReadOnly(true);
        definition.setTimeout(Duration.ofSeconds(5));
        return new MicronautTransactionPolicy(transactionOperations, definition); // <2>
    }
}
// end::policy[]
