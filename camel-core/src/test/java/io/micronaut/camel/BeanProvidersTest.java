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
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.annotation.Requires;
import io.micronaut.inject.qualifiers.Qualifiers;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BeanProvidersTest {

    @Test
    void theOnlyBeanIsFound() {
        try (ApplicationContext context = run("single")) {
            assertEquals(Optional.of(new Greeting("only")), BeanProviders.findSingle(greetings(context), null));
        }
    }

    @Test
    void thePrimaryBeanIsFoundAmongSeveral() {
        try (ApplicationContext context = run("primary")) {
            // several beans match, so BeanProvider.isResolvable() does not account for the primary one
            assertFalse(greetings(context).isResolvable());
            assertEquals(Optional.of(new Greeting("primary")), BeanProviders.findSingle(greetings(context), null));
        }
    }

    @Test
    void noBeanIsFoundAmongSeveralWithoutAPrimaryOne() {
        try (ApplicationContext context = run("several")) {
            assertTrue(BeanProviders.findSingle(greetings(context), null).isEmpty());
        }
    }

    @Test
    void beansAreSelectedByQualifier() {
        try (ApplicationContext context = run("several")) {
            assertEquals(Optional.of(new Greeting("second")),
                BeanProviders.findSingle(greetings(context), Qualifiers.byName("second")));
            assertTrue(BeanProviders.findSingle(greetings(context), Qualifiers.byName("third")).isEmpty());
        }
    }

    private static BeanProvider<Greeting> greetings(ApplicationContext context) {
        return context.getBean(BeanProvider.argumentOf(Greeting.class));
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
