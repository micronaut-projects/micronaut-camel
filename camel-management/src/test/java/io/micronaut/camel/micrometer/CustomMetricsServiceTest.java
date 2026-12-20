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
package io.micronaut.camel.micrometer;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.spi.CamelMetricsService;
import org.apache.camel.support.service.ServiceSupport;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "CustomMetricsServiceTest")
@Property(name = "camel.metrics.enabled", value = "true")
class CustomMetricsServiceTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ApplicationContext applicationContext;

    @Test
    void anApplicationMetricsServiceReplacesTheMicronautOne() {
        assertInstanceOf(ApplicationMetricsService.class, camelContext.hasService(CamelMetricsService.class));
        assertInstanceOf(ApplicationMetricsService.class, applicationContext.getBean(CamelMetricsService.class));
        assertTrue(((ApplicationMetricsService) camelContext.hasService(CamelMetricsService.class)).isStarted());
    }

    @Singleton
    @Requires(property = "spec.name", value = "CustomMetricsServiceTest")
    static class ApplicationMetricsService extends ServiceSupport implements CamelMetricsService {

        private CamelContext camelContext;

        @Override
        public CamelContext getCamelContext() {
            return camelContext;
        }

        @Override
        public void setCamelContext(CamelContext camelContext) {
            this.camelContext = camelContext;
        }
    }
}
