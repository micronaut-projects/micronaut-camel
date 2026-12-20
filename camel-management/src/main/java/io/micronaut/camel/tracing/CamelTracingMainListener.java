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
package io.micronaut.camel.tracing;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.StringUtils;
import io.micronaut.tracing.opentelemetry.instrument.http.server.OpenTelemetryServerFilter;
import jakarta.inject.Singleton;
import org.apache.camel.main.BaseMainSupport;
import org.apache.camel.main.MainListenerSupport;
import org.apache.camel.opentelemetry2.OpenTelemetryTracer;
import org.apache.camel.spi.CamelTracingService;
import org.apache.camel.telemetry.Tracer;

/**
 * Keeps Camel from tracing the HTTP requests that Micronaut already traces.
 *
 * <p>When Micronaut traces its HTTP server ({@code micronaut-tracing-opentelemetry-http}), a request to a
 * {@code platform-http} route would get two server spans: Micronaut's and the span of Camel's consumer. Unless
 * {@code camel.opentelemetry2.exclude-patterns} is set, Camel's tracer excludes the {@code platform-http}
 * endpoints, so the spans of the route are children of Micronaut's server span.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Requires(classes = {OpenTelemetryTracer.class, OpenTelemetryServerFilter.class})
@Requires(beans = OpenTelemetryServerFilter.class)
@Requires(property = CamelOpenTelemetryFactory.ENABLED, notEquals = StringUtils.FALSE)
@Internal
final class CamelTracingMainListener extends MainListenerSupport {

    /**
     * The endpoints that Micronaut's HTTP server tracing already traces.
     */
    static final String HTTP_SERVER_PATTERNS = "platform-http:*";

    @Override
    public void afterConfigure(BaseMainSupport main) {
        // camel-main has created the tracer and applied the camel.opentelemetry2.* options
        if (main.getCamelContext().hasService(CamelTracingService.class) instanceof Tracer tracer
            && tracer.getExcludePatterns() == null) {
            tracer.setExcludePatterns(HTTP_SERVER_PATTERNS);
        }
    }
}
