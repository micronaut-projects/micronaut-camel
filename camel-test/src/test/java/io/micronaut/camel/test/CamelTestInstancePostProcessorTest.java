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
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Requires;
import io.micronaut.test.context.TestContext;
import io.micronaut.test.context.TestExecutionListener;
import org.apache.camel.CamelContext;
import org.apache.camel.impl.engine.DefaultCamelBeanPostProcessor;
import org.apache.camel.spi.CamelBeanPostProcessor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * A test instance goes through Camel's post-processor as a marked application bean does.
 */
class CamelTestInstancePostProcessorTest {

    @Test
    void theInstanceIsInitializedWhenCamelsPostProcessorGivesBackNone() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "CamelTestInstancePostProcessorTest"))) {
            CamelContext camel = context.getBean(CamelContext.class);
            InitializingPostProcessor postProcessor = new InitializingPostProcessor(camel);
            camel.getCamelContextExtension().addContextPlugin(CamelBeanPostProcessor.class, postProcessor);
            TestExecutionListener listener = context.getBeansOfType(TestExecutionListener.class).stream()
                .filter(CamelTestInstancePostProcessor.class::isInstance)
                .findFirst()
                .orElseThrow();
            Specification specification = new Specification();
            TestContext testContext = new TestContext(context, Specification.class, null, specification, null, "feature", false);

            listener.beforeTestExecution(testContext);
            listener.afterTestExecution(testContext);

            assertSame(specification, postProcessor.initialized);
        }
    }

    @Prototype
    @CamelPostProcess
    @Requires(property = "spec.name", value = "CamelTestInstancePostProcessorTest")
    static class Specification {
    }

    /**
     * Camel's post-processor, giving back none before initialization.
     */
    static final class InitializingPostProcessor extends DefaultCamelBeanPostProcessor {

        @Nullable Object initialized;

        InitializingPostProcessor(CamelContext camelContext) {
            super(camelContext);
        }

        @Override
        public @Nullable Object postProcessBeforeInitialization(Object bean, String beanName) {
            return null;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            initialized = bean;
            return bean;
        }
    }
}
