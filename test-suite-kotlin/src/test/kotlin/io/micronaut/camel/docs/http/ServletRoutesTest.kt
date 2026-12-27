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
package io.micronaut.camel.docs.http

import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.apache.camel.CamelContext
import org.apache.camel.component.servlet.ServletEndpoint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The routes need a servlet container of Micronaut Servlet to be served, which the Netty server of the test suite
 * is not: the servlet module tests the serving, this test the endpoints that the routes consume from.
 */
@MicronautTest(environments = ["docs-servlet"], startApplication = false)
class ServletRoutesTest {

    @Inject
    lateinit var camelContext: CamelContext

    @Test
    fun theRoutesAndTheRestServicesConsumeFromServletEndpoints() {
        // the consumers of the REST services are servlet endpoints too
        val paths = camelContext.endpoints.filterIsInstance<ServletEndpoint>().map { it.path }

        assertTrue(paths.containsAll(listOf("/hello", "/orders")), paths.toString())
        assertEquals("servlet", camelContext.restConfiguration?.component)
    }
}
