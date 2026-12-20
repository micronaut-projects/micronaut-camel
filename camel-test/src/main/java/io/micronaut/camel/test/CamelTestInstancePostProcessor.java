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

import io.micronaut.camel.inject.CamelPostProcess;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.test.context.TestContext;
import io.micronaut.test.context.TestExecutionListener;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.Consumer;
import org.apache.camel.ConsumerTemplate;
import org.apache.camel.FluentProducerTemplate;
import org.apache.camel.Producer;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.impl.engine.SubscribeMethodProcessor;
import org.apache.camel.spi.CamelBeanPostProcessor;
import org.apache.camel.support.PluginHelper;
import org.apache.camel.support.service.ServiceHelper;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Applies Camel's bean post-processor to a test instance marked with {@link CamelPostProcess}, as
 * Groovy tests are: Micronaut Test injects test instances without creating them as beans.
 *
 * <p>An instance is processed once, before its first test, so a test class whose instance is shared
 * by its tests does not subscribe its {@code @Consume} methods twice. When a test framework creates
 * an instance per test, as Spock does, the services that Camel created for the previous instance,
 * such as the consumers of its {@code @Consume} methods, are stopped and removed first, so that the
 * consumers of the new instance can take over their endpoints.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@Internal
@Requires(classes = TestExecutionListener.class)
final class CamelTestInstancePostProcessor implements TestExecutionListener {

    private final BeanContext beanContext;
    private final BeanProvider<CamelContext> camelContext;
    private @Nullable Object processedInstance;
    private List<Object> processedServices = List.of();

    /**
     * @param beanContext  The bean context
     * @param camelContext The Camel context
     */
    CamelTestInstancePostProcessor(BeanContext beanContext, BeanProvider<CamelContext> camelContext) {
        this.beanContext = beanContext;
        this.camelContext = camelContext;
    }

    @Override
    public synchronized void beforeTestExecution(TestContext testContext) throws Exception {
        Object testInstance = testContext.getTestInstance();
        if (testInstance == null || testInstance == processedInstance || !isMarked(testInstance)) {
            return;
        }
        CamelContext context = camelContext.get();
        releaseProcessedInstance(context);
        Set<Object> servicesBefore = services(context);
        String name = testInstance.getClass().getName();
        CamelBeanPostProcessor postProcessor = PluginHelper.getBeanPostProcessor(context);
        Object processed = postProcessor.postProcessBeforeInitialization(testInstance, name);
        postProcessor.postProcessAfterInitialization(processed, name);
        processedInstance = testInstance;
        processedServices = services(context).stream()
            .filter(service -> !servicesBefore.contains(service) && isInjectionService(service))
            .toList();
    }

    @Override
    public synchronized void afterTestClass(TestContext testContext) throws Exception {
        if (processedInstance != null) {
            releaseProcessedInstance(camelContext.get());
        }
    }

    /**
     * Stops and removes the services that Camel created for the last processed test instance.
     *
     * @param context The Camel context
     * @throws Exception if a service fails to stop
     */
    private void releaseProcessedInstance(CamelContext context) throws Exception {
        for (Object service : processedServices) {
            context.removeService(service);
            ServiceHelper.stopAndShutdownService(service);
        }
        processedServices = List.of();
        processedInstance = null;
    }

    /**
     * @param context The Camel context
     * @return The services of the Camel context, by identity
     */
    private static Set<Object> services(CamelContext context) {
        Set<Object> services = Collections.newSetFromMap(new IdentityHashMap<>());
        services.addAll(context.hasServices(Object.class));
        return services;
    }

    /**
     * @param service A service of the Camel context
     * @return Whether Camel creates it for a member of a bean, rather than sharing it, as it shares components:
     * the processor that calls the {@code @Consume} methods of an endpoint, and its consumer, too, since Camel
     * adds the methods of another instance to the processor of the endpoint if there is one
     */
    private static boolean isInjectionService(Object service) {
        return service instanceof Consumer || service instanceof SubscribeMethodProcessor || service instanceof Producer
            || service instanceof ProducerTemplate || service instanceof FluentProducerTemplate || service instanceof ConsumerTemplate;
    }

    private boolean isMarked(Object testInstance) {
        // the marker is in the annotation metadata of the test class, not in its bytecode
        return beanContext.findBeanDefinition(testInstance.getClass())
            .filter(definition -> definition.hasStereotype(CamelPostProcess.class))
            .isPresent();
    }
}
