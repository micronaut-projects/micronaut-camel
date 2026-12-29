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
package io.micronaut.camel;

import io.micronaut.core.annotation.Internal;
import org.apache.camel.CamelContext;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.main.SimpleMain;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bootstraps Camel inside a Micronaut application with camel-main.
 *
 * <p>Initialization runs camel-main's configuration, which reads every {@code camel.*} option from
 * the Micronaut environment. Routes are collected later, in {@link #startRoutes()}, once the
 * {@link CamelContext} bean exists, so route builders can inject it.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class MicronautCamelMain extends SimpleMain {

    private final AtomicBoolean shutdown = new AtomicBoolean();
    private final MicronautRoutesCollector micronautRoutesCollector = new MicronautRoutesCollector();
    private volatile boolean routesEnabled;

    /**
     * @param camelContext The Camel context to bootstrap
     */
    MicronautCamelMain(CamelContext camelContext) {
        super(camelContext);
        // the Micronaut environment is the only source of properties
        setPropertyPlaceholderLocations("false");
        // the JVM system properties are a property source of the Micronaut environment, with its precedence: camel-main
        // does not read them again, as it would bind the map options that Micronaut flattens to dotted keys, such as
        // -Dcamel.rest.api-properties.api.title, as nested options. camel.main.auto-configuration-system-properties-enabled
        // still turns its own reading back on
        configure().setAutoConfigurationSystemPropertiesEnabled(false);
        setRoutesCollector(micronautRoutesCollector);
    }

    /**
     * Collects the routes from the registry and the route resources, then starts Camel, unless a test
     * asked for the context to be left stopped with {@link DefaultCamelContext#setNoStart(boolean)}
     * while camel-main starts it.
     *
     * @throws Exception if the routes cannot be added or Camel fails to start
     */
    void startRoutes() throws Exception {
        init();
        if (!routesEnabled) {
            routesEnabled = true;
            configureRoutes(camelContext);
        }
        // a listener, such as the one of @UseAdviceWith in tests, may set Camel's static no-start option of the
        // thread while the context starts: it is restored, so a failed start does not leave it for the next context
        boolean noStart = DefaultCamelContext.isNoStart();
        try {
            start();
        } finally {
            DefaultCamelContext.setNoStart(noStart);
        }
    }

    /**
     * Stops Camel and releases its resources. Only the first call does: Camel is stopped when the
     * application shuts down and again when this bean is destroyed.
     */
    void shutdownCamel() {
        if (!shutdown.compareAndSet(false, true)) {
            return;
        }
        try {
            stop();
        } finally {
            camelContext.shutdown();
        }
    }

    @Override
    protected void modelineRoutes(CamelContext camelContext) throws Exception {
        // Camel reads the route resources here first, and would only report that no loader supports XML
        micronautRoutesCollector.rejectXmlRoutes(camelContext, mainConfigurationProperties.getRoutesExcludePattern(),
            mainConfigurationProperties.getRoutesIncludePattern());
        super.modelineRoutes(camelContext);
    }

    @Override
    protected void configureRoutes(CamelContext camelContext) throws Exception {
        if (routesEnabled) {
            super.configureRoutes(camelContext);
        }
    }
}
