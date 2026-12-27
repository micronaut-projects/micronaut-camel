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
package io.micronaut.camel.test;

import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.inject.BeanDefinition;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.main.BaseMainSupport;
import org.apache.camel.main.MainListenerSupport;
import org.apache.camel.support.DefaultAutoMockInterceptStrategy;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.annotation.Annotation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Applies the Camel test annotations of the running Micronaut test, such as {@link MockEndpoints},
 * while Camel is configured and before its routes start.
 *
 * <p>The annotations are read from the annotation metadata of the test class, which a test written in a
 * language that does not retain them on the class at runtime, such as Python, still has.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Internal
@Requires(property = CamelTestAnnotations.ACTIVE_TEST_CLASS)
final class CamelTestAnnotations extends MainListenerSupport {

    /**
     * The property in which Micronaut Test stores the class of the running test.
     */
    static final String ACTIVE_TEST_CLASS = "micronaut.test.active.spec.clazz";

    /**
     * The property setting the directory of the route coverage files of {@link EnableRouteCoverage}.
     */
    static final String ROUTE_COVERAGE_DIRECTORY = "micronaut.camel.test.route-coverage.directory";

    private static final Logger LOG = LoggerFactory.getLogger(CamelTestAnnotations.class);
    private static final String ALL_ENDPOINTS = "*";
    private static final String TIME_UNIT = "timeUnit";
    private static final int DEFAULT_SHUTDOWN_TIMEOUT_SECONDS = 10;
    private static final String SHUTDOWN_TIMEOUT = "camel.main.shutdown-timeout";
    private static final String SHUTDOWN_TIMEOUT_CAMEL_CASE = "camel.main.shutdownTimeout";
    private static final String MANAGED_CAMEL_CONTEXT = "org.apache.camel.api.management.ManagedCamelContext";

    private final Environment environment;
    private final Class<?> testClass;
    private final AnnotationMetadata testMetadata;
    private final AtomicReference<@Nullable RouteCoverageDumper> routeCoverage = new AtomicReference<>();

    /**
     * @param environment The environment
     * @param beanContext The bean context
     */
    CamelTestAnnotations(Environment environment, BeanContext beanContext) {
        this.environment = environment;
        this.testClass = environment.getRequiredProperty(ACTIVE_TEST_CLASS, Class.class);
        this.testMetadata = beanContext.findBeanDefinition(testClass)
            .map(BeanDefinition::getAnnotationMetadata)
            .orElse(AnnotationMetadata.EMPTY_METADATA);
    }

    @Override
    public void afterConfigure(BaseMainSupport main) {
        CamelContext camelContext = main.getCamelContext();
        applyShutdownTimeout(camelContext);

        AnnotationValue<MockEndpoints> mockEndpoints = annotation(MockEndpoints.class);
        if (mockEndpoints != null) {
            mock(camelContext, mockEndpoints.stringValue().orElse(ALL_ENDPOINTS), false);
        }
        AnnotationValue<MockEndpointsAndSkip> mockAndSkip = annotation(MockEndpointsAndSkip.class);
        if (mockAndSkip != null) {
            mock(camelContext, mockAndSkip.stringValue().orElse(ALL_ENDPOINTS), true);
        }
        AnnotationValue<ExcludeRoutes> excludeRoutes = annotation(ExcludeRoutes.class);
        if (excludeRoutes != null) {
            excludeRoutes(main, excludeRoutes.stringValues());
        }
        AnnotationValue<AutoStartupExclude> autoStartupExclude = annotation(AutoStartupExclude.class);
        if (autoStartupExclude != null) {
            autoStartupExclude.stringValue().ifPresent(camelContext::setAutoStartupExcludePattern);
        }
        if (annotation(EnableRouteCoverage.class) != null) {
            enableRouteCoverage(camelContext);
        }
    }

    @Override
    public void beforeStart(BaseMainSupport main) {
        if (leavesContextStopped()) {
            LOG.info("Not starting the Camel context of {}: the test starts it after advising the routes", testClass.getName());
            // Camel's option is a static one of the thread: it is only set while camel-main starts the
            // context, so that it cannot leak into the next test, and camel-main restores it if the start fails
            DefaultCamelContext.setNoStart(true);
        }
    }

    @Override
    public void afterStart(BaseMainSupport main) {
        if (leavesContextStopped()) {
            DefaultCamelContext.setNoStart(false);
        }
    }

    private boolean leavesContextStopped() {
        AnnotationValue<UseAdviceWith> useAdviceWith = annotation(UseAdviceWith.class);
        return useAdviceWith != null && useAdviceWith.booleanValue(AnnotationMetadata.VALUE_MEMBER).orElse(true);
    }

    /**
     * Excludes the route builders of a test with camel-main's Java route exclude pattern, an option of
     * this context only, rather than with Camel's static exclude option, which outlives the test.
     *
     * @param main       camel-main
     * @param classNames The class names of the route builders to exclude
     */
    private void excludeRoutes(BaseMainSupport main, String[] classNames) {
        String excluded = Arrays.stream(classNames)
            .map(className -> className.replace('.', '/'))
            .collect(Collectors.joining(","));
        LOG.info("Excluding routes {} from the Camel context of {}", excluded, testClass.getName());
        String configured = main.configure().getJavaRoutesExcludePattern();
        main.configure().setJavaRoutesExcludePattern(
            configured == null || configured.isBlank() ? excluded : configured + "," + excluded);
    }

    /**
     * Records the test method that runs, which names the route coverage file.
     *
     * @param testMethod The name of the test method
     */
    void testMethodStarted(String testMethod) {
        RouteCoverageDumper dumper = routeCoverage.get();
        if (dumper != null) {
            dumper.setTestMethod(testMethod);
        }
    }

    private void enableRouteCoverage(CamelContext camelContext) {
        if (!ClassUtils.isPresent(MANAGED_CAMEL_CONTEXT, CamelTestAnnotations.class.getClassLoader())) {
            LOG.warn("Cannot dump the route coverage of {}: add the camel-management dependency", testClass.getName());
            return;
        }
        Path directory = environment.getProperty(ROUTE_COVERAGE_DIRECTORY, String.class)
            .map(Path::of)
            .orElseGet(CamelTestAnnotations::defaultRouteCoverageDirectory);
        RouteCoverageDumper dumper = new RouteCoverageDumper(testClass.getName(), directory);
        routeCoverage.set(dumper);
        RouteCoverageDumper.registerDomConverter(camelContext);
        camelContext.getManagementStrategy().addEventNotifier(dumper);
        LOG.info("Dumping the route coverage of {} to {} when Camel stops", testClass.getName(), directory);
    }

    // the build directory: target for a Maven project, build otherwise
    private static Path defaultRouteCoverageDirectory() {
        boolean maven = Files.exists(Path.of("pom.xml"))
            && !Files.exists(Path.of("build.gradle")) && !Files.exists(Path.of("build.gradle.kts"));
        return Path.of(maven ? "target" : "build", "camel-route-coverage");
    }

    /**
     * Sets the shutdown timeout of the test: the one of its {@link ShutdownTimeout} annotation, else
     * the {@code camel.main.shutdown-timeout} the application configures, else 10 seconds.
     *
     * @param camelContext The Camel context
     */
    private void applyShutdownTimeout(CamelContext camelContext) {
        AnnotationValue<ShutdownTimeout> shutdownTimeout = annotation(ShutdownTimeout.class);
        if (shutdownTimeout == null && isShutdownTimeoutConfigured()) {
            // camel-main has applied it already
            return;
        }
        int timeout = shutdownTimeout != null ? shutdownTimeout.intValue().orElse(DEFAULT_SHUTDOWN_TIMEOUT_SECONDS) : DEFAULT_SHUTDOWN_TIMEOUT_SECONDS;
        TimeUnit unit = shutdownTimeout != null ? shutdownTimeout.enumValue(TIME_UNIT, TimeUnit.class).orElse(TimeUnit.SECONDS) : TimeUnit.SECONDS;
        camelContext.getShutdownStrategy().setTimeout(timeout);
        camelContext.getShutdownStrategy().setTimeUnit(unit);
    }

    private boolean isShutdownTimeoutConfigured() {
        return environment.containsProperty(SHUTDOWN_TIMEOUT) || environment.containsProperty(SHUTDOWN_TIMEOUT_CAMEL_CASE);
    }

    private void mock(CamelContext camelContext, String pattern, boolean skip) {
        String resolved = camelContext.resolvePropertyPlaceholders(pattern);
        LOG.info("Mocking{} the endpoints matching {} in the Camel context of {}", skip ? " and skipping" : "", resolved,
            testClass.getName());
        camelContext.getCamelContextExtension().registerAutoMockInterceptStrategy(new DefaultAutoMockInterceptStrategy(resolved, skip));
    }

    /**
     * Reads an annotation of the test from its annotation metadata, rather than synthesizing it, since a
     * synthesized annotation is a proxy, which a native image only has if it is registered. A test class
     * without a bean definition has no annotation metadata, so its annotation is then read from the class.
     * The members that are not set may be missing, so their defaults are applied by the callers.
     *
     * @param type The annotation type
     * @param <A>  The annotation type
     * @return The annotation, if the test has it
     */
    private <A extends Annotation> @Nullable AnnotationValue<A> annotation(Class<A> type) {
        AnnotationValue<A> value = testMetadata.findAnnotation(type).orElse(null);
        if (value != null) {
            return value;
        }
        A annotation = testClass.getAnnotation(type);
        return annotation != null ? AnnotationValue.builder(type).members(members(annotation)).build() : null;
    }

    /**
     * Reads the members with their accessors, so that a native image needs no reflection on their methods.
     *
     * @param annotation One of the Camel test annotations
     * @return Its members, with classes and enum constants by name, as in annotation metadata
     */
    private static Map<CharSequence, Object> members(Annotation annotation) {
        return switch (annotation) {
            case MockEndpoints mock -> Map.of(AnnotationMetadata.VALUE_MEMBER, mock.value());
            case MockEndpointsAndSkip mock -> Map.of(AnnotationMetadata.VALUE_MEMBER, mock.value());
            case ExcludeRoutes exclude -> Map.of(AnnotationMetadata.VALUE_MEMBER,
                Arrays.stream(exclude.value()).map(Class::getName).toArray(String[]::new));
            case AutoStartupExclude exclude -> Map.of(AnnotationMetadata.VALUE_MEMBER, exclude.value());
            case UseAdviceWith advice -> Map.of(AnnotationMetadata.VALUE_MEMBER, advice.value());
            case ShutdownTimeout timeout -> Map.of(AnnotationMetadata.VALUE_MEMBER, timeout.value(),
                TIME_UNIT, timeout.timeUnit().name());
            case EnableRouteCoverage _ -> Map.of();
            default -> throw new IllegalArgumentException("Not a Camel test annotation: " + annotation);
        };
    }
}
