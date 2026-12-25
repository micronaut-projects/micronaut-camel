// tag::repository[]
import { SyncCache } from "java:io.micronaut.cache";
import { MicronautCacheIdempotentRepository } from "java:io.micronaut.camel.cache";
import { Factory } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { IdempotentRepository } from "java:org.apache.camel.spi";

@Factory
export class ImportRepositories {

    @Singleton
    @Named("imports")
    imports(@Named("imports") cache: SyncCache<any>): IdempotentRepository { // <1>
        return new MicronautCacheIdempotentRepository(cache);
    }
}
// end::repository[]
