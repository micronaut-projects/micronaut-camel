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
package io.micronaut.camel.graal;

import io.micronaut.camel.test.MockEndpoints;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.junit.jupiter.api.Test;

/**
 * The Camel test annotations, which are read from the annotation metadata of the test in a native image.
 */
@MicronautTest
@Property(name = "spec.name", value = "NativeMockEndpointsTest")
@MockEndpoints("log:audit*")
class NativeMockEndpointsTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Test
    void theEndpointsOfTheTestAreMocked() throws Exception {
        MockEndpoint audit = camelContext.getEndpoint("mock:log:audit", MockEndpoint.class);
        audit.expectedBodiesReceived("refund");

        producerTemplate.sendBody("direct:refunds", "refund");

        audit.assertIsSatisfied();
    }

    @Singleton
    @Requires(property = "spec.name", value = "NativeMockEndpointsTest")
    static class RefundRoutes extends RouteBuilder {

        @Override
        public void configure() {
            from("direct:refunds").to("log:audit");
        }
    }
}
