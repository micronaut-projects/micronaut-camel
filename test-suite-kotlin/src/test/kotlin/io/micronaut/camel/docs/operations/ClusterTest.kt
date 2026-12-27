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
package io.micronaut.camel.docs.operations

import io.micronaut.context.annotation.Requires
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.apache.camel.CamelContext
import org.apache.camel.builder.RouteBuilder
import org.apache.camel.cluster.CamelClusterService
import org.apache.camel.component.file.cluster.FileLockClusterService
import org.apache.camel.component.mock.MockEndpoint
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/**
 * The lock files are in a new directory of the build (see application-docs-cluster.yml).
 */
@MicronautTest(environments = ["docs-cluster"], startApplication = false)
class ClusterTest {

    @Inject
    lateinit var camelContext: CamelContext

    @Test
    fun theLeaderConsumesFromTheTimer() {
        assertInstanceOf(FileLockClusterService::class.java, camelContext.hasService(CamelClusterService::class.java))

        val reports = camelContext.getEndpoint("mock:report", MockEndpoint::class.java)
        reports.expectedMinimumMessageCount(1)
        // the only instance acquires the leadership once the cluster service has started
        reports.setResultWaitTime(30000)
        reports.assertIsSatisfied()
    }

    @Singleton
    @Requires(env = ["docs-cluster"])
    class ReportSink : RouteBuilder() {

        override fun configure() {
            from("direct:report").to("mock:report")
        }
    }
}
