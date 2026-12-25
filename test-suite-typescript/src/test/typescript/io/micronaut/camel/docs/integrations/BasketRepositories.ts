// tag::repository[]
import { SyncCache } from "java:io.micronaut.cache";
import { MicronautCacheAggregationRepository } from "java:io.micronaut.camel.cache";
import { JsonExchangeCodec } from "java:io.micronaut.camel.json";
import { Factory } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { AggregationRepository } from "java:org.apache.camel.spi";

@Factory
export class BasketRepositories {

    @Singleton
    @Named("baskets")
    baskets(
        @Named("baskets") cache: SyncCache<any>, // <1>
        codec: JsonExchangeCodec): AggregationRepository { // <2>
        return new MicronautCacheAggregationRepository(cache, codec);
    }
}
// end::repository[]
