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
package io.micronaut.camel.servlet.mapping;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.util.Toggleable;

/**
 * Configures the registration of Camel's servlet with the servlet container of the application, by the
 * {@code micronaut-camel-servlet} module. The properties are those of Camel Spring Boot.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@ConfigurationProperties(CamelServletConfiguration.PREFIX)
public class CamelServletConfiguration implements Toggleable {

    /**
     * The prefix of the properties.
     */
    public static final String PREFIX = "camel.servlet.mapping";

    /**
     * The default of {@link #isEnabled()}.
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_ENABLED = false;

    /**
     * The default of {@link #getContextPath()}.
     */
    @SuppressWarnings("WeakerAccess")
    public static final String DEFAULT_CONTEXT_PATH = "/camel/*";

    /**
     * The default of {@link #getServletName()}.
     */
    @SuppressWarnings("WeakerAccess")
    public static final String DEFAULT_SERVLET_NAME = "CamelServlet";

    private boolean enabled = DEFAULT_ENABLED;
    private String contextPath = DEFAULT_CONTEXT_PATH;
    private String servletName = DEFAULT_SERVLET_NAME;

    /**
     * @return Whether Camel's servlet is registered
     */
    @Override
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Whether Camel's servlet is registered, to serve the routes that consume from servlet: endpoints,
     * which the Micronaut server filters do not protect. Default value ({@value #DEFAULT_ENABLED}).
     *
     * @param enabled Whether the servlet is registered
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * @return The URL mapping of the servlet, below the context path of the server
     */
    public String getContextPath() {
        return contextPath;
    }

    /**
     * The URL mapping of the servlet, below the context path of the server, micronaut.server.context-path.
     * Default value ({@value #DEFAULT_CONTEXT_PATH}).
     *
     * @param contextPath The URL mapping
     */
    public void setContextPath(String contextPath) {
        this.contextPath = contextPath;
    }

    /**
     * @return The name of the servlet
     */
    public String getServletName() {
        return servletName;
    }

    /**
     * The name of the servlet. The endpoints are served by the servlet that their servletName option names,
     * CamelServlet by default: when the name changes, also set
     * camel.component.servlet.servlet-name. Default value ({@value #DEFAULT_SERVLET_NAME}).
     *
     * @param servletName The name of the servlet
     */
    public void setServletName(String servletName) {
        this.servletName = servletName;
    }
}
