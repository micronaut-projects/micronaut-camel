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
package io.micronaut.camel.docs.jsonschema

import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

@MicronautTest(environments = 'docs-jsonschema-api')
class OrderApiTest extends Specification {

    @Inject
    @Client('/')
    HttpClient client

    void 'the Order component is the generated schema'() {
        when:
        String document = client.toBlocking().retrieve('/api-doc').replace(' ', '')

        then:
        document.contains('"Order":{')
        // the exclusive minimum of @Positive, which the schema of Camel leaves out
        document.contains('"exclusiveMinimum":true')
    }
}
