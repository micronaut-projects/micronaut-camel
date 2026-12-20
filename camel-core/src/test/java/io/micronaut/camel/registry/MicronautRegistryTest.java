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
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class MicronautRegistryTest {

    private ApplicationContext context;
    private MicronautRegistry registry;

    @BeforeEach
    void start() {
        Beans.FALLBACK_CREATED.set(0);
        Beans.PRIMARY_TICKETS.set(0);
        Beans.OTHER_TICKETS.set(0);
        context = ApplicationContext.run(Map.of("spec.name", "MicronautRegistryTest"));
        registry = new MicronautRegistry(new MicronautBeanRepository(context));
    }

    @AfterEach
    void stop() {
        context.close();
    }

    @Test
    void aSingleBeanLookupOnlyCreatesTheSelectedBean() {
        Codec codec = registry.findSingleByType(Codec.class);

        assertSame(context.getBean(Codec.class), codec);
        assertEquals("primary", codec.name());
        assertEquals(0, Beans.FALLBACK_CREATED.get());
    }

    @Test
    void aSingleBeanLookupIsAmbiguousWhenCamelAlsoHasABeanOfTheType() {
        registry.bind("camelCodec", Codec.class, new Codec("camel"));

        assertNull(registry.findSingleByType(Codec.class));
        assertEquals(0, Beans.FALLBACK_CREATED.get());
    }

    @Test
    void aSingleBeanLookupFindsTheOnlyCamelBeanOfAType() {
        Format format = new Format();
        registry.bind("format", Format.class, format);

        assertSame(format, registry.findSingleByType(Format.class));
    }

    @Test
    void aSingleBeanLookupFindsTheOnlyMicronautBeanBoundUnderACamelAlias() {
        Signer signer = context.getBean(Signer.class);
        registry.bind("alias", signer);

        assertSame(signer, registry.findSingleByType(Signer.class));
    }

    @Test
    void aSingleBeanLookupFindsThePrimaryMicronautBeanBoundUnderACamelAlias() {
        Codec primary = context.getBean(Codec.class);
        registry.bind("alias", primary);

        assertSame(primary, registry.findSingleByType(Codec.class));
        assertEquals(0, Beans.FALLBACK_CREATED.get());
    }

    @Test
    void aSingleBeanLookupCreatesOnlyThePrimaryPrototype() {
        Ticket ticket = registry.findSingleByType(Ticket.class);

        assertEquals("primary", ticket.name());
        assertEquals(1, Beans.PRIMARY_TICKETS.get());
        assertEquals(0, Beans.OTHER_TICKETS.get());
    }

    @Test
    void aSingleBeanLookupIgnoresAPrimaryBeanInternalToCamel() {
        Stamp stamp = registry.findSingleByType(Stamp.class);

        assertEquals("visible", stamp.name());
    }

    record Codec(String name) {
    }

    record Ticket(String name) {
    }

    record Stamp(String name) {
    }

    static final class Format {
    }

    @Singleton
    @Requires(property = "spec.name", value = "MicronautRegistryTest")
    static final class Signer {
    }

    @Factory
    @Requires(property = "spec.name", value = "MicronautRegistryTest")
    static class Beans {

        static final AtomicInteger FALLBACK_CREATED = new AtomicInteger();
        static final AtomicInteger PRIMARY_TICKETS = new AtomicInteger();
        static final AtomicInteger OTHER_TICKETS = new AtomicInteger();

        @Singleton
        @Primary
        Codec primaryCodec() {
            return new Codec("primary");
        }

        @Singleton
        @Named("fallback")
        Codec fallbackCodec() {
            FALLBACK_CREATED.incrementAndGet();
            throw new IllegalStateException("The fallback codec is not configured");
        }

        @Prototype
        @Primary
        Ticket primaryTicket() {
            PRIMARY_TICKETS.incrementAndGet();
            return new Ticket("primary");
        }

        @Prototype
        @Named("other")
        Ticket otherTicket() {
            OTHER_TICKETS.incrementAndGet();
            return new Ticket("other");
        }

        @Singleton
        @Primary
        @CamelInternal
        Stamp internalStamp() {
            return new Stamp("internal");
        }

        @Singleton
        Stamp visibleStamp() {
            return new Stamp("visible");
        }
    }
}
