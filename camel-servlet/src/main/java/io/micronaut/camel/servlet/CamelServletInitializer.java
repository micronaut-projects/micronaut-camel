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
package io.micronaut.camel.servlet;

import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.util.StringUtils;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import jakarta.servlet.ServletContainerInitializer;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRegistration;
import org.apache.camel.component.servlet.CamelHttpTransportServlet;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Serial;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Registers Camel's servlet with the servlet containers of Micronaut Servlet, which run the
 * {@link ServletContainerInitializer} beans of the application. The routes that consume from
 * {@code servlet:} endpoints, and the REST DSL with the {@code servlet} component, are then served
 * by the container, next to the Micronaut servlet.
 *
 * <p>The servlet is only registered when {@code camel.servlet.mapping.enabled} is {@code true}: unlike the Micronaut
 * routes, its requests are not seen by the Micronaut server filters, such as those of Micronaut Security, so adding
 * the module does not by itself expose routes that the security of the application does not cover.</p>
 *
 * <p>The container hands the requests below the mapping of the servlet, {@code /camel/*} by
 * default, to Camel's servlet directly: the Micronaut server filters, such as those of Micronaut
 * Security, CORS and tracing, do not apply to them, and the Micronaut routes below the mapping are
 * not reachable. The initializer fails when the mapping is already the mapping of another servlet,
 * and logs a warning for the Micronaut routes that the mapping hides from the Micronaut servlet.</p>
 *
 * <p>The {@code camel.servlet.mapping.*} options of Camel Spring Boot configure the registration.
 * They are not {@code @ConfigurationProperties}: the module holds the generated configuration of
 * the {@code servlet} component, and Micronaut writes the configuration metadata of a single
 * annotation processing round.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Internal
@Requires(classes = ServletContainerInitializer.class)
@Requires(property = CamelServletInitializer.PREFIX + ".enabled", value = StringUtils.TRUE)
final class CamelServletInitializer implements ServletContainerInitializer {

    /**
     * The prefix of the options.
     */
    static final String PREFIX = "camel.servlet.mapping";

    private static final Logger LOG = LoggerFactory.getLogger(CamelServletInitializer.class);
    private static final String ROUTER = "io.micronaut.web.router.Router";

    private final String contextPath;
    private final String servletName;
    private final String micronautMapping;
    private final BeanContext beanContext;
    private final AtomicReference<@Nullable OwnedServlet> servlet = new AtomicReference<>();

    /**
     * @param contextPath The URL mapping of the servlet, below the context path of the server
     * @param servletName The name of the servlet, which is the {@code servletName} of the endpoints it serves
     * @param micronautMapping The URL mapping of the Micronaut servlet
     * @param beanContext The bean context, to find the Micronaut routes that the mapping hides
     */
    CamelServletInitializer(@Value("${" + PREFIX + ".context-path:/camel/*}") String contextPath,
                            @Value("${" + PREFIX + ".servlet-name:CamelServlet}") String servletName,
                            @Value("${micronaut.servlet.mapping:/*}") String micronautMapping,
                            BeanContext beanContext) {
        this.contextPath = contextPath;
        this.servletName = servletName;
        this.micronautMapping = micronautMapping;
        this.beanContext = beanContext;
    }

    @Override
    public void onStartup(@Nullable Set<Class<?>> classes, ServletContext servletContext) {
        if (contextPath.equals(micronautMapping)) {
            // the containers report the conflict to the servlet registered second, which may be the Micronaut servlet
            throw conflict(Set.of(contextPath));
        }
        OwnedServlet camelServlet = new OwnedServlet();
        ServletRegistration.Dynamic registration = servletContext.addServlet(servletName, camelServlet);
        if (registration == null) {
            throw new IllegalStateException("A servlet named " + servletName + " is already registered: set "
                + PREFIX + ".servlet-name");
        }
        Set<String> conflicts = registration.addMapping(contextPath);
        if (!conflicts.isEmpty()) {
            // the container then maps none of the patterns: the Camel servlet would serve nothing
            throw conflict(conflicts);
        }
        registration.setLoadOnStartup(1);
        registration.setAsyncSupported(true);
        servlet.set(camelServlet);
        warnOfHiddenRoutes();
    }

    private IllegalStateException conflict(Set<String> mappings) {
        return new IllegalStateException("The mapping " + mappings + " of the Camel servlet " + servletName
            + " is the mapping of another servlet, such as the Micronaut servlet: set " + PREFIX
            + ".context-path to another mapping, such as /camel/*");
    }

    /**
     * Destroys the servlet when the application stops, if the container has not: Undertow does
     * not, and the servlet must leave Camel's registry of servlets, which belongs to the JVM.
     */
    @PreDestroy
    void destroyServlet() {
        OwnedServlet camelServlet = servlet.getAndSet(null);
        if (camelServlet != null) {
            camelServlet.destroy();
        }
    }

    private void warnOfHiddenRoutes() {
        if (!LOG.isWarnEnabled() || !ClassUtils.isPresent(ROUTER, getClass().getClassLoader())) {
            return;
        }
        try {
            List<String> hidden = MicronautRoutes.hiddenBy(beanContext, contextPath, micronautMapping);
            if (!hidden.isEmpty()) {
                LOG.warn("The Camel servlet {}, mapped to {}, receives the requests to these Micronaut routes, which "
                        + "Micronaut then does not serve: {}. Set {}.context-path to another mapping to serve them",
                    servletName, contextPath, hidden, PREFIX);
            }
        } catch (RuntimeException e) {
            LOG.debug("Could not list the Micronaut routes below the mapping {} of the Camel servlet", contextPath, e);
        }
    }

    /**
     * Camel's servlet, destroyed once.
     */
    private static final class OwnedServlet extends CamelHttpTransportServlet {

        @Serial
        private static final long serialVersionUID = 1L;

        private final AtomicBoolean destroyed = new AtomicBoolean();

        @Override
        public void destroy() {
            // the container and the initializer may both destroy the servlet, concurrently
            if (getServletConfig() != null && destroyed.compareAndSet(false, true)) {
                super.destroy();
            }
        }
    }
}
