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

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BeanProvidersTest {

    @Test
    void theOnlyBeanIsFound() {
        try (ApplicationContext context = run("single")) {
            assertEquals(Optional.of(new Greeting("only")), BeanProviders.findSingle(context, Greeting.class));
        }
    }

    @Test
    void thePrimaryBeanIsFoundAmongSeveral() {
        try (ApplicationContext context = run("primary")) {
            assertEquals(Optional.of(new Greeting("primary")), BeanProviders.findSingle(context, Greeting.class));
        }
    }

    @Test
    void noBeanIsFoundAmongSeveralWithoutAPrimaryOne() {
        try (ApplicationContext context = run("several")) {
            assertTrue(BeanProviders.findSingle(context, Greeting.class).isEmpty());
        }
    }

    @Test
    void beansAreSelectedByNameAndDefinition() {
        try (ApplicationContext context = run("several")) {
            assertEquals(Optional.of(new Greeting("second")),
                BeanProviders.findSingle(context, Greeting.class, "second", definition -> true));
            assertTrue(BeanProviders.findSingle(context, Greeting.class, "third", definition -> true).isEmpty());
            assertTrue(BeanProviders.findSingle(context, Greeting.class, null, definition -> false).isEmpty());
        }
    }

    private static ApplicationContext run(String spec) {
        return ApplicationContext.run(Map.of("spec.name", "BeanProvidersTest", "greetings", spec));
    }

    record Greeting(String text) {
    }

    @Factory
    @Requires(property = "spec.name", value = "BeanProvidersTest")
    static class Greetings {

        @Bean
        @Singleton
        @Requires(property = "greetings", value = "single")
        Greeting only() {
            return new Greeting("only");
        }

        @Bean
        @Singleton
        @Primary
        @Requires(property = "greetings", value = "primary")
        Greeting primary() {
            return new Greeting("primary");
        }

        @Bean
        @Singleton
        @Named("first")
        @Requires(property = "greetings", notEquals = "single")
        Greeting first() {
            return new Greeting("first");
        }

        @Bean
        @Singleton
        @Named("second")
        @Requires(property = "greetings", notEquals = "single")
        Greeting second() {
            return new Greeting("second");
        }
    }
}
