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
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import org.apache.camel.CamelContext
import org.apache.camel.Converter
import org.apache.camel.EndpointInject
import org.apache.camel.ProducerTemplate
import spock.lang.Specification

/**
 * A Groovy converter class can also use Camel's injection annotations.
 */
@MicronautTest
@Property(name = 'spec.name', value = 'ConvertingSpec')
class ConvertingSpec extends Specification {

    @Inject
    CamelContext camelContext

    @Inject
    Temperatures temperatures

    void 'the converters of a Groovy converter class with Camel members are registered and the members injected'() {
        expect:
        camelContext.typeConverter.convertTo(Temperature, '21') == new Temperature(21)
        temperatures.audit != null
    }
}

class Temperature {
    final int degrees

    Temperature(int degrees) {
        this.degrees = degrees
    }

    @Override
    boolean equals(Object other) {
        other instanceof Temperature && other.degrees == degrees
    }

    @Override
    int hashCode() {
        degrees
    }
}

@Converter
@Requires(property = 'spec.name', value = 'ConvertingSpec')
class Temperatures {

    @EndpointInject('direct:audit')
    ProducerTemplate audit

    @Converter
    static Temperature toTemperature(String degrees) {
        new Temperature(degrees as int)
    }
}
