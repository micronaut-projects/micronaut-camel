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
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import org.apache.camel.Consume
import org.apache.camel.EndpointInject
import org.apache.camel.ProducerTemplate
import spock.lang.Specification

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Camel applies its annotations to each Spock feature instance once, and the consumer of the
 * previous instance makes way for the next one.
 */
@MicronautTest
@Property(name = 'spec.name', value = 'ConsumingSpec')
class ConsumingSpec extends Specification {

    static final List<String> RECEIVED = new CopyOnWriteArrayList<>()

    @EndpointInject('direct:greetings')
    ProducerTemplate greetings

    @Consume('direct:greetings')
    void receive(String greeting) {
        RECEIVED.add(greeting + ' ' + System.identityHashCode(this))
    }

    void setup() {
        RECEIVED.clear()
    }

    void 'the first feature consumes with its instance'() {
        when:
        greetings.sendBody('hello')

        then:
        RECEIVED == ['hello ' + System.identityHashCode(this)]
    }

    void 'the second feature consumes with its own instance'() {
        when:
        greetings.sendBody('hi')

        then:
        RECEIVED == ['hi ' + System.identityHashCode(this)]
    }

    void 'a third feature still has a single consumer'() {
        when:
        greetings.sendBody('hey')

        then:
        RECEIVED == ['hey ' + System.identityHashCode(this)]
    }
}
