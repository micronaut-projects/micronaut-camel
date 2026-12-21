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
import jakarta.inject.Singleton;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelContextAware;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Map;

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
