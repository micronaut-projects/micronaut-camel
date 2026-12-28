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
package io.micronaut.camel.docs.nativeimage;

import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@MicronautTest(environments = "docs-native", startApplication = false)
class PriceServiceTest {

    @Inject
    ProducerTemplate producer;

    @Test
    void aRouteCallsTheBean() {
        assertEquals(50, producer.requestBody("direct:price-of", "chair", Integer.class));
    }

    @Singleton
    @Requires(env = "docs-native")
    static class PriceRoutes extends RouteBuilder {

        @Override
        public void configure() {
            from("direct:price-of")
                .bean(PriceService.class, "priceOf");
        }
    }
}
