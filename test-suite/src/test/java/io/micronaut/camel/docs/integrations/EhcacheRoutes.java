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

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.ehcache.EhcacheConstants;

@Singleton
@Requires(env = "docs-ehcache")
public class EhcacheRoutes extends RouteBuilder {

    @Override
    public void configure() {
        // tag::routes[]
        from("direct:cache-order")
            .setHeader(EhcacheConstants.ACTION, constant(EhcacheConstants.ACTION_PUT))
            .setHeader(EhcacheConstants.KEY, header("orderId"))
            .to("ehcache:orders"); // <1>
        // end::routes[]
    }
}
