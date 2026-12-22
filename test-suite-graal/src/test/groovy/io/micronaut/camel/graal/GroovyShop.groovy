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
package io.micronaut.camel.graal

import groovy.transform.CompileStatic
import jakarta.inject.Singleton
import org.apache.camel.Produce

/**
 * A Groovy bean with a {@code @Produce} interface, which Camel's post-processor proxies at runtime. The interface is
 * used by this bean only, so the native test fails if the Groovy metadata does not register its proxy.
 */
@CompileStatic
@Singleton
class GroovyShop implements NativeCamelTest.OrderTaker {

    @Produce('mock:groovy-orders')
    NativeCamelTest.GroovyOrders orders

    @Override
    void order(String order) {
        orders.send(order)
    }
}
