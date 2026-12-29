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
package io.micronaut.camel.docs.http

import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.json.JsonMapper
import io.micronaut.json.tree.JsonNode
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

@MicronautTest(environments = 'docs-openapi')
class PetApiTest extends Specification {

    @Inject
    @Client('/')
    HttpClient client

    @Inject
    JsonMapper jsonMapper

    void 'serves the OpenAPI document below the context path'() {
        when:
        String document = client.toBlocking().retrieve('/api/api-doc')
        JsonNode openApi = jsonMapper.readValue(document, JsonNode)

        then:
        openApi.get('info').get('title').stringValue == 'Pet API'
        openApi.get('paths').get('/pets') != null
    }
}
