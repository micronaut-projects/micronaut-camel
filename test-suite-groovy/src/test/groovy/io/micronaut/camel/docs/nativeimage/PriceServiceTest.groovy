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
package io.micronaut.camel.docs.nativeimage

import io.micronaut.context.annotation.Requires
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.apache.camel.ProducerTemplate
import org.apache.camel.builder.RouteBuilder
import spock.lang.Specification

@MicronautTest(environments = 'docs-native', startApplication = false)
class PriceServiceTest extends Specification {

    @Inject
    ProducerTemplate producer

    void 'a route calls the bean'() {
        expect:
        producer.requestBody('direct:price-of', 'chair', Integer) == 50
    }

    @Singleton
    @Requires(env = 'docs-native')
    static class PriceRoutes extends RouteBuilder {

        @Override
        void configure() {
            from('direct:price-of').bean(PriceService, 'priceOf')
        }
    }
}
