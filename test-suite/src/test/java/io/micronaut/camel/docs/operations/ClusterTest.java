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
package io.micronaut.camel.docs.operations;

import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.cluster.CamelClusterService;
import org.apache.camel.component.file.cluster.FileLockClusterService;
import org.apache.camel.component.mock.MockEndpoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@MicronautTest(environments = "docs-cluster", startApplication = false)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClusterTest implements TestPropertyProvider {

    @Inject
    CamelContext camelContext;

    @Override
    public Map<String, String> getProperties() {
        try {
            return Map.of("cluster.root", Files.createTempDirectory("cluster").toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void theLeaderConsumesFromTheTimer() throws InterruptedException {
        assertInstanceOf(FileLockClusterService.class, camelContext.hasService(CamelClusterService.class));

        MockEndpoint reports = camelContext.getEndpoint("mock:report", MockEndpoint.class);
        reports.expectedMinimumMessageCount(1);
        // the only instance acquires the leadership once the cluster service has started
        reports.setResultWaitTime(TimeUnit.SECONDS.toMillis(30));
        reports.assertIsSatisfied();
    }

    @Singleton
    @Requires(env = "docs-cluster")
    static class ReportSink extends RouteBuilder {

        @Override
        public void configure() {
            from("direct:report").to("mock:report");
        }
    }
}
