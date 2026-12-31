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
import org.apache.camel.Predicate;
import org.apache.camel.Processor;
import org.apache.camel.Producer;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.impl.engine.SubscribeMethodProcessor;
import org.apache.camel.spi.CamelBeanPostProcessor;
import org.apache.camel.support.PluginHelper;
import org.apache.camel.support.service.ServiceHelper;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Applies Camel's bean post-processor to a test instance marked with {@link CamelPostProcess}, as
 * Groovy tests are: Micronaut Test injects test instances without creating them as beans. Also records the
 * running test method for {@link EnableRouteCoverage}.
 *
 * <p>An instance is processed before its test, once however many of its tests run at the same time, and the services
 * that Camel created for it, such as the consumers of its {@code @Consume} methods and its producer templates, are
 * stopped and removed after its last running test, so that the consumers of the next instance, as Spock creates one
 * per feature, can take over their endpoints. Camel adds the {@code @Consume} methods of an instance to the consumer
 * of an endpoint that another instance created: a service is therefore released once every instance processed
 * while it existed has finished, so that features that run at the same time keep their services. Since Camel calls the
 * first method of an endpoint that matches an exchange, the methods of an instance stop matching once it has finished:
 * they stay in the consumers that running instances still use, as removing them could break a running dispatch, and
 * are stopped with those consumers.</p>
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
    // the processed instances that have tests running, with their number of running tests
    private final Map<Object, Integer> running = new IdentityHashMap<>();
    // the services that Camel created for the processed instances, with the instances that may use them
    private final Map<Object, Set<Object>> services = new IdentityHashMap<>();
    // the switches that stop the @Consume methods of the running instances from matching
    private final Map<Object, AtomicBoolean> finished = new IdentityHashMap<>();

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
        if (testContext.getTestMethod() instanceof Method method) {
            // names the route coverage file of @EnableRouteCoverage: Spock feature methods have generated names, so
            // their feature names are used, which RouteCoverageDumper turns into safe file names
            String name = method.getName().contains("$") && testContext.getTestName() != null ? testContext.getTestName() : method.getName();
            beanContext.findBean(CamelTestAnnotations.class).ifPresent(annotations -> annotations.testMethodStarted(name));
        }
        Object testInstance = testContext.getTestInstance();
        if (testInstance == null || !isMarked(testInstance)) {
            return;
        }
        Integer tests = running.get(testInstance);
        if (tests != null) {
            running.put(testInstance, tests + 1);
        } else {
            process(testInstance);
        }
    }

    /**
     * Applies Camel's post-processor to a test instance, and records what Camel created for it.
     *
     * @param testInstance The test instance
     * @throws Exception if the post-processor fails
     */
    private void process(Object testInstance) throws Exception {
        CamelContext context = camelContext.get();
        Set<Object> servicesBefore = services(context);
        Map<SubscribeMethodProcessor, Set<Processor>> handlersBefore = handlers(context);
        String name = testInstance.getClass().getName();
        CamelBeanPostProcessor postProcessor = PluginHelper.getBeanPostProcessor(context);
        // as for a marked application bean: the instance is initialized if Camel's post-processor gives back none
        Object processed = postProcessor.postProcessBeforeInitialization(testInstance, name);
        postProcessor.postProcessAfterInitialization(processed != null ? processed : testInstance, name);
        running.put(testInstance, 1);
        finished.put(testInstance, gateNewMethods(context, handlersBefore));
        // the instance may have added its methods to the consumers of the running instances
        for (Set<Object> users : services.values()) {
            users.add(testInstance);
        }
        for (Object service : services(context)) {
            if (!servicesBefore.contains(service) && isInjectionService(service)) {
                Set<Object> users = identitySet();
                users.add(testInstance);
                services.put(service, users);
            }
        }
    }

    /**
     * Gates the {@code @Consume} methods that Camel has added to its consumers.
     *
     * @param context        The Camel context
     * @param handlersBefore The methods of the consumers before
     * @return The switch that stops the added methods from matching
     */
    private static AtomicBoolean gateNewMethods(CamelContext context, Map<SubscribeMethodProcessor, Set<Processor>> handlersBefore) {
        AtomicBoolean done = new AtomicBoolean();
        for (Map.Entry<SubscribeMethodProcessor, Set<Processor>> entry : handlers(context).entrySet()) {
            Set<Processor> before = handlersBefore.getOrDefault(entry.getKey(), Set.of());
            for (Processor method : entry.getValue()) {
                if (!before.contains(method)) {
                    gate(entry.getKey(), method, done);
                }
            }
        }
        return done;
    }

    @Override
    public synchronized void afterTestExecution(TestContext testContext) throws Exception {
        Object testInstance = testContext.getTestInstance();
        Integer tests = testInstance != null ? running.get(testInstance) : null;
        if (tests == null) {
            return;
        }
        if (tests > 1) {
            running.put(testInstance, tests - 1);
        } else {
            release(testInstance);
        }
    }

    @Override
    public synchronized void afterTestClass(TestContext testContext) throws Exception {
        // the instances of the class whose tests did not finish, such as when a test framework skipped a callback
        for (Object instance : List.copyOf(running.keySet())) {
            if (instance.getClass() == testContext.getTestClass()) {
                release(instance);
            }
        }
    }

    /**
     * Stops the methods of a test instance from matching, and stops and removes the services that Camel created for
     * it that no other running instance may use.
     *
     * @param testInstance The test instance
     * @throws Exception if a service fails to stop
     */
    private void release(Object testInstance) throws Exception {
        running.remove(testInstance);
        AtomicBoolean done = finished.remove(testInstance);
        if (done != null) {
            done.set(true);
        }
        CamelContext context = null;
        for (Iterator<Map.Entry<Object, Set<Object>>> entries = services.entrySet().iterator(); entries.hasNext(); ) {
            Map.Entry<Object, Set<Object>> entry = entries.next();
            Object service = entry.getKey();
            Set<Object> users = entry.getValue();
            users.remove(testInstance);
            if (users.isEmpty()) {
                entries.remove();
                if (context == null) {
                    context = camelContext.get();
                }
                context.removeService(service);
                ServiceHelper.stopAndShutdownService(service);
            }
        }
    }

    /**
     * @param context The Camel context
     * @return The services of the Camel context, by identity
     */
    private static Set<Object> services(CamelContext context) {
        Set<Object> services = identitySet();
        services.addAll(context.hasServices(Object.class));
        return services;
    }

    /**
     * @param context The Camel context
     * @return The processors of the {@code @Consume} methods of the Camel context, by the processor of their endpoint
     */
    private static Map<SubscribeMethodProcessor, Set<Processor>> handlers(CamelContext context) {
        Map<SubscribeMethodProcessor, Set<Processor>> handlers = new IdentityHashMap<>();
        for (SubscribeMethodProcessor processor : context.hasServices(SubscribeMethodProcessor.class)) {
            Set<Processor> methods = identitySet();
            methods.addAll(processor.next());
            handlers.put(processor, methods);
        }
        return handlers;
    }

    /**
     * Makes a {@code @Consume} method of a test instance match no exchange once the instance has finished. The processor
     * of an endpoint calls the first method that matches, with no way to remove one: replacing the predicate of a method
     * leaves the order of its methods as it is, which a dispatch may be going through.
     *
     * @param processor The processor of the endpoint
     * @param method    The processor of the method
     * @param finished  Whether the instance has finished
     */
    private static void gate(SubscribeMethodProcessor processor, Processor method, AtomicBoolean finished) {
        @SuppressWarnings("unchecked")
        Map<Object, Predicate> methods = (Map<Object, Predicate>) SubscribedMethods.METHODS.get(processor);
        // checked again after a match, since the instance may finish while the predicate runs
        methods.computeIfPresent(method, (_, predicate) -> exchange -> !finished.get() && predicate.matches(exchange) && !finished.get());
    }

    private static <T> Set<T> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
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

    /**
     * The private methods of a {@link SubscribeMethodProcessor}, which gates the methods of the test instances.
     */
    private static final class SubscribedMethods {

        static final VarHandle METHODS;

        static {
            try {
                METHODS = MethodHandles.privateLookupIn(SubscribeMethodProcessor.class, MethodHandles.lookup())
                    .findVarHandle(SubscribeMethodProcessor.class, "methods", Map.class);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("The methods of Camel's SubscribeMethodProcessor cannot be read", e);
            }
        }

        private SubscribedMethods() {
        }
    }
}
