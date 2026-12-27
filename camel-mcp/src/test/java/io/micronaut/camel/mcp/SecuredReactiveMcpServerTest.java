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
package io.micronaut.camel.mcp;

import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;

/**
 * The security context of the reactive stateless server.
 */
@MicronautTest
@Property(name = "spec.name", value = AbstractSecuredMcpServerTest.SPEC)
@Property(name = "micronaut.mcp.server.transport", value = "HTTP")
@Property(name = "micronaut.mcp.server.reactive", value = "true")
@Property(name = "micronaut.security.enabled", value = "true")
@Property(name = "micronaut.security.intercept-url-map[0].pattern", value = "/mcp/**")
@Property(name = "micronaut.security.intercept-url-map[0].access[0]", value = "isAuthenticated()")
@Property(name = "camel.server.mcp-enabled", value = "true")
@Property(name = "camel.server.mcp-tags", value = "weather")
class SecuredReactiveMcpServerTest extends AbstractSecuredMcpServerTest {
}
