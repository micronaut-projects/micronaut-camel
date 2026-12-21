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
package io.micronaut.camel.convert;

import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.spi.TypeConverterRegistry;
import org.apache.camel.support.DefaultExchange;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A converter method that needs the exchange, such as a Kotlin function whose exchange parameter is not nullable,
 * converts only when Camel converts with an exchange.
 */
class GeneratedTypeConverterLoaderTest {

    @Test
    void aConverterThatNeedsTheExchangeConvertsOnlyWithAnExchange() throws Exception {
        try (CamelContext camel = new DefaultCamelContext()) {
            new ExchangeLoader().load(camel.getTypeConverterRegistry());
            camel.start();
            Exchange exchange = new DefaultExchange(camel);
            exchange.setProperty("currency", "EUR");

            assertEquals(new Price("EUR", "12"), camel.getTypeConverter().convertTo(Price.class, exchange, "12"));
            assertNull(camel.getTypeConverter().convertTo(Price.class, "12"), "not converted without an exchange");
        }
    }

    record Price(String currency, String amount) {
    }

    /**
     * As the loader of a Kotlin converter whose exchange parameter is not nullable is generated.
     */
    static final class ExchangeLoader extends GeneratedTypeConverterLoader {

        @Override
        public void load(TypeConverterRegistry registry) {
            addExchangeConverter(registry, String.class, Price.class, false, 0);
        }

        @Override
        protected @Nullable Object convert(int index, @Nullable Exchange exchange, Object value) {
            // never called without an exchange
            return new Price(exchange.getProperty("currency", String.class), (String) value);
        }
    }
}
