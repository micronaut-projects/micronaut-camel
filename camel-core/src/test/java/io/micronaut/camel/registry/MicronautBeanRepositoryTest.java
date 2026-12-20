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
package io.micronaut.camel.registry;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.EachProperty;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.annotation.Requires;
import io.micronaut.inject.qualifiers.Qualifiers;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.apache.camel.builder.LambdaRouteBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class MicronautBeanRepositoryTest {

    private ApplicationContext context;
    private MicronautBeanRepository repository;

    @BeforeEach
    void start() {
        context = ApplicationContext.run(Map.of(
            "spec.name", "MicronautBeanRepositoryTest",
            "repository-test.mailers.alpha.host", "alpha.example.com",
            "repository-test.mailers.beta.host", "beta.example.com"));
        repository = new MicronautBeanRepository(context);
    }

    @AfterEach
    void stop() {
        context.close();
    }

    @Test
    void looksUpABeanByNameAndType() {
        assertSame(context.getBean(Pricer.class), repository.lookupByNameAndType("pricing", Pricer.class));
    }

    @Test
    void looksUpByNameAmongTheBeansOfTheTypeWhenTheNameIsAmbiguous() {
        // two beans are named "audit", but only one of them is an AuditFormatter
        assertNull(repository.lookupByName("audit"));
        assertInstanceOf(AuditFormatter.class, repository.lookupByNameAndType("audit", AuditFormatter.class));
    }

    @Test
    void findsTheSingleBeanOfAType() {
        assertSame(context.getBean(Pricer.class), repository.findSingleByType(Pricer.class));
    }

    @Test
    void findsNoSingleBeanWhenThereIsNoneOrSeveral() {
        assertNull(repository.findSingleByType(Runnable.class));
        assertNull(repository.findSingleByType(Notifier.class));
    }

    @Test
    void theSingleBeanIsThePrimaryAmongTheVisibleBeans() {
        // the @Primary Greeter is internal to Camel, so the two visible greeters are ambiguous
        assertNull(repository.findSingleByType(Greeter.class));
        assertInstanceOf(DefaultClock.class, repository.findSingleByType(Clock.class));
    }

    @Test
    void namesEachPropertyBeansByTheirConfigurationName() {
        Map<String, MailerConfig> mailers = repository.findByTypeWithName(MailerConfig.class);

        assertEquals(Set.of("alpha", "beta"), mailers.keySet());
        assertEquals("alpha.example.com", mailers.get("alpha").getHost());
        assertEquals("beta.example.com", mailers.get("beta").getHost());
        assertEquals("beta.example.com", repository.lookupByNameAndType("beta", MailerConfig.class).getHost());
    }

    @Test
    void findsEveryBeanOfATypeWhenUnnamedFactoryBeansShareAName() {
        Map<String, LambdaRouteBuilder> builders = repository.findByTypeWithName(LambdaRouteBuilder.class);

        // both beans are named after their type, and neither has a qualifier that claims the name
        assertEquals(Set.of("lambdaRouteBuilder#1", "lambdaRouteBuilder#2"), builders.keySet());
        assertEquals(2, Set.copyOf(builders.values()).size());
        assertNull(repository.lookupByName("lambdaRouteBuilder"));
    }

    @Test
    void aBeanNamedByItsQualifierKeepsTheNameItSharesWithAnotherBean() {
        Map<String, Reporter> reporters = repository.findByTypeWithName(Reporter.class);

        assertEquals(Set.of("reporter", "reporter#1"), reporters.keySet());
        assertInstanceOf(NamedReporter.class, reporters.get("reporter"));
        assertEquals(Reporter.class, reporters.get("reporter#1").getClass());
        assertSame(reporters.get("reporter"), repository.lookupByName("reporter"));
    }

    @Test
    void looksUpEveryBeanByTheNameItIsFoundWith() {
        for (Class<?> type : List.of(Reporter.class, LambdaRouteBuilder.class, MailerConfig.class, Codec.class)) {
            Map<String, ?> beans = repository.findByTypeWithName(type);
            beans.forEach((name, bean) -> {
                assertSame(bean, repository.lookupByNameAndType(name, type), name);
                if (name.contains("#")) {
                    assertSame(bean, repository.lookupByName(name), name);
                }
            });
        }
        Map<String, Codec> codecs = repository.findByTypeWithName(Codec.class);
        assertEquals(Set.of("fast", "fastCodec"), codecs.keySet());
        assertInstanceOf(Fast.class, repository.lookupByNameAndType("fast", Codec.class));
        assertInstanceOf(Fast.class, repository.lookupByNameAndType("Fast", Codec.class));
        assertInstanceOf(FastCodec.class, repository.lookupByNameAndType("FastCodec", Codec.class));
        assertInstanceOf(FastCodec.class, repository.lookupByNameAndType("fastCodec", Codec.class));
        assertNull(repository.lookupByName("reporter#9"));
        assertNull(repository.lookupByNameAndType("reporter#1", Pricer.class));
    }

    @Test
    void findsABeanRegisteredAfterAFailedLookup() {
        assertNull(repository.lookupByName("lateArrival"));

        LateArrival bean = new LateArrival();
        context.registerSingleton(LateArrival.class, bean, Qualifiers.byName("lateArrival"));

        assertSame(bean, repository.lookupByName("lateArrival"));
    }

    interface Codec {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class Fast implements Codec {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class FastCodec implements Codec {
    }

    interface Pricer {
    }

    interface Notifier {
    }

    @Singleton
    @Named("pricing")
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class PricingService implements Pricer {
    }

    @Singleton
    @Named("audit")
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class Auditor {
    }

    @Singleton
    @Named("audit")
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class AuditFormatter {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class EmailNotifier implements Notifier {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class SmsNotifier implements Notifier {
    }

    interface Greeter {
    }

    interface Clock {
    }

    @Singleton
    @Primary
    @CamelInternal
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class InternalGreeter implements Greeter, Clock {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class EnglishGreeter implements Greeter {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class FrenchGreeter implements Greeter, Clock {
    }

    @Singleton
    @Primary
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class DefaultClock implements Clock {
    }

    @EachProperty("repository-test.mailers")
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class MailerConfig {

        private String host;

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }
    }

    static final class LateArrival {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class Reporter {
    }

    @Singleton
    @Named("reporter")
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class NamedReporter extends Reporter {
    }

    @Factory
    @Requires(property = "spec.name", value = "MicronautBeanRepositoryTest")
    static class RouteBuilders {

        @Singleton
        LambdaRouteBuilder greetings() {
            return routes -> routes.from("direct:greetings").to("mock:greetings");
        }

        @Singleton
        LambdaRouteBuilder farewells() {
            return routes -> routes.from("direct:farewells").to("mock:farewells");
        }
    }
}
