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
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.apache.camel.CamelContext
import org.apache.camel.builder.RouteBuilder
import org.apache.camel.cluster.CamelClusterService
import org.apache.camel.component.file.cluster.FileLockClusterService
import org.apache.camel.component.mock.MockEndpoint
import spock.lang.Specification

/**
 * The lock files are in a new directory of the build (see application-docs-cluster.yml).
 */
@MicronautTest(environments = 'docs-cluster', startApplication = false)
class ClusterTest extends Specification {

    @Inject
    CamelContext camelContext

    void 'the leader consumes from the timer'() {
        given:
        MockEndpoint reports = camelContext.getEndpoint('mock:report', MockEndpoint)
        reports.expectedMinimumMessageCount(1)
        // the only instance acquires the leadership once the cluster service has started
        reports.resultWaitTime = 30000

        expect:
        camelContext.hasService(CamelClusterService) instanceof FileLockClusterService
        reports.assertIsSatisfied()
    }

    @Singleton
    @Requires(env = 'docs-cluster')
    static class ReportSink extends RouteBuilder {

        @Override
        void configure() {
            from('direct:report').to('mock:report')
        }
    }
}
