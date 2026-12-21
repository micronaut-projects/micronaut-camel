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
package io.micronaut.camel.docs.integrations

import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import org.apache.camel.CamelContext
import org.apache.camel.component.google.pubsub.GooglePubsubEndpoint
import spock.lang.Specification

/**
 * The routes are not started (see application-docs-pubsub.yml): the subscription is not consumed, but the endpoint
 * that the route consumes from is the one of the project of the application.
 */
@MicronautTest(environments = 'docs-pubsub', startApplication = false)
class PubSubRoutesTest extends Specification {

    @Inject
    CamelContext camelContext

    void 'consumes from the subscription of the project of the application'() {
        when:
        GooglePubsubEndpoint endpoint = camelContext.routes*.endpoint.find { it instanceof GooglePubsubEndpoint }

        then:
        endpoint.projectId == 'docs-project'
        endpoint.destinationName == 'orders-subscription'
    }
}
