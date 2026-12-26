/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.camel.docs.integrations;

// tag::routes[]
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import org.apache.camel.builder.RouteBuilder;

@Singleton
@Requires(property = "redis.uri")
public class OrderCacheRoutes extends RouteBuilder {

    @Override
    public void configure() {
        from("direct:cache-order")
            .setHeader("CamelRedis.Key", simple("order:${header.orderId}"))
            .setHeader("CamelRedis.Timeout", constant(3600))
            .to("micronaut-redis:setex") // <1>
            .to("micronaut-redis:publish?channels=orders"); // <2>

        from("direct:find-order")
            .setHeader("CamelRedis.Key", simple("order:${header.orderId}"))
            .to("micronaut-redis:get"); // <3>

        from("micronaut-redis:subscribe?channels=orders") // <4>
            .to("micronaut-redis:incr?key=orders:count"); // <5>
    }
}
// end::routes[]
