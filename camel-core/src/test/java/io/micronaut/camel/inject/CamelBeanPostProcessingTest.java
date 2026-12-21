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
package io.micronaut.camel.inject;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanIdentifier;
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelContextAware;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.impl.engine.DefaultCamelBeanPostProcessor;
import org.apache.camel.spi.CamelBeanPostProcessor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The beans marked with {@link CamelPostProcess}, as Groovy beans with Camel annotations are, go through Camel's
 * bean post-processor when they are created.
 */
class CamelBeanPostProcessingTest {

    @Test
    void camelPostProcessesAMarkedBean() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "CamelBeanPostProcessingTest"))) {
            Aware aware = context.getBean(Aware.class);

            // Camel's post-processor gives the Camel context to a CamelContextAware bean
            assertSame(context.getBean(CamelContext.class), aware.getCamelContext());
        }
    }

    @Test
    void theBeanStaysWhenCamelsPostProcessorGivesBackNone() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "CamelBeanPostProcessingTest"));
             CamelContext camel = new DefaultCamelContext()) {
            BeanDefinition<Aware> definition = context.getBeanDefinition(Aware.class);
            ScriptedPostProcessor postProcessor = new ScriptedPostProcessor(camel);
            camel.getCamelContextExtension().addContextPlugin(CamelBeanPostProcessor.class, postProcessor);
            CamelBeanPostProcessing processing = new CamelBeanPostProcessing(() -> camel);
            Aware bean = new Aware();

            // none before initialization: the bean is initialized, and stays
            postProcessor.before = _ -> null;
            postProcessor.after = _ -> null;
            assertSame(bean, processing.onCreated(event(context, definition, bean)));
            assertSame(bean, postProcessor.initialized);

            // a replacement before initialization, and none after: the replacement stays
            Aware replacement = new Aware();
            postProcessor.before = _ -> replacement;
            assertSame(replacement, processing.onCreated(event(context, definition, bean)));
            assertSame(replacement, postProcessor.initialized);
        }
    }

    private static BeanCreatedEvent<Object> event(ApplicationContext context, BeanDefinition<Aware> definition, Aware bean) {
        @SuppressWarnings("unchecked")
        BeanDefinition<Object> objectDefinition = (BeanDefinition<Object>) (BeanDefinition<?>) definition;
        return new BeanCreatedEvent<>(context, objectDefinition, BeanIdentifier.of("aware"), bean);
    }

    /**
     * Camel's post-processor, giving back what the test chooses.
     */
    static final class ScriptedPostProcessor extends DefaultCamelBeanPostProcessor {

        UnaryOperator<@Nullable Object> before = bean -> bean;
        UnaryOperator<@Nullable Object> after = bean -> bean;
        @Nullable Object initialized;

        ScriptedPostProcessor(CamelContext camelContext) {
            super(camelContext);
        }

        @Override
        public @Nullable Object postProcessBeforeInitialization(Object bean, String beanName) {
            return before.apply(bean);
        }

        @Override
        public @Nullable Object postProcessAfterInitialization(Object bean, String beanName) {
            initialized = bean;
            return after.apply(bean);
        }
    }

    @Singleton
    @CamelPostProcess
    @Requires(property = "spec.name", value = "CamelBeanPostProcessingTest")
    static class Aware implements CamelContextAware {

        private @Nullable CamelContext camelContext;

        @Override
        public @Nullable CamelContext getCamelContext() {
            return camelContext;
        }

        @Override
        public void setCamelContext(CamelContext camelContext) {
            this.camelContext = camelContext;
        }
    }
}
