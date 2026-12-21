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
package io.micronaut.camel.annotations

import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.apache.camel.CamelContext
import org.apache.camel.Converter
import org.apache.camel.Endpoint
import org.apache.camel.Exchange
import org.apache.camel.EndpointInject
import org.apache.camel.Produce
import org.apache.camel.component.mock.MockEndpoint
import org.apache.camel.support.DefaultExchange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/**
 * The sources that Camel's annotations generate in Kotlin name the types of nested classes and of
 * other packages, and inject converter beans.
 */
@MicronautTest
@Property(name = "spec.name", value = "GeneratedSourcesTest")
@Property(name = "kotlin.suffix", value = "!")
class GeneratedSourcesTest {

    @Inject
    lateinit var camelContext: CamelContext

    @Inject
    lateinit var endpoints: Endpoints

    @Test
    fun anEndpointAndAMockEndpointCanBeInjectedIntoOneBean() {
        assertEquals("mock://kotlin", endpoints.endpoint.endpointUri)
        assertSame(camelContext.getEndpoint("mock:kotlin"), endpoints.mock)
    }

    @Test
    fun nestedProducedInterfacesAreInjected() {
        assertTrue(Proxy.isProxyClass(endpoints.shout.javaClass))
    }

    @Test
    fun converterBeansAreInjectedIntoTheirLoader() {
        assertEquals(Shout("hi!"), camelContext.typeConverter.mandatoryConvertTo(Shout::class.java, "hi"))
    }

    @Test
    fun aConverterWithANonNullExchangeIsOnlyUsedWithAnExchange() {
        val exchange = DefaultExchange(camelContext)

        assertEquals(Tagged("a:" + exchange.exchangeId), camelContext.typeConverter.mandatoryConvertTo(Tagged::class.java, exchange, "a"))
        assertNull(camelContext.typeConverter.convertTo(Tagged::class.java, "a"), "not converted without an exchange")
        assertEquals(Labelled("a:false"), camelContext.typeConverter.mandatoryConvertTo(Labelled::class.java, "a"))
        assertEquals(Labelled("a:true"), camelContext.typeConverter.mandatoryConvertTo(Labelled::class.java, exchange, "a"))
    }

    interface Shouter {
        fun shout(text: String)
    }
}

data class Shout(val text: String)

data class Tagged(val text: String)

data class Labelled(val text: String)

@Converter
class ExchangeConverters {

    @Converter
    fun toTagged(text: String, exchange: Exchange): Tagged = Tagged(text + ":" + exchange.exchangeId)

    @Converter
    fun toLabelled(text: String, exchange: Exchange?): Labelled = Labelled(text + ":" + (exchange != null))
}

@Singleton
@Requires(property = "spec.name", value = "GeneratedSourcesTest")
class Endpoints {

    @field:EndpointInject("mock:kotlin")
    lateinit var endpoint: Endpoint

    @field:EndpointInject("mock:kotlin")
    lateinit var mock: MockEndpoint

    @field:Produce("direct:shout")
    lateinit var shout: GeneratedSourcesTest.Shouter
}

@Singleton
@Converter
@Requires(property = "spec.name", value = "GeneratedSourcesTest")
class ShoutConverters(@Value("\${kotlin.suffix}") private val suffix: String) {

    @Converter
    fun toShout(text: String): Shout = Shout(text + suffix)
}
