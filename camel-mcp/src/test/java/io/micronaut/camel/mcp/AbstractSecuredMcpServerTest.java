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

import io.micronaut.camel.security.MicronautSecurityAuthorizationPolicy;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.json.JsonMapper;
import io.micronaut.security.authentication.AuthenticationFailureReason;
import io.micronaut.security.authentication.AuthenticationRequest;
import io.micronaut.security.authentication.AuthenticationResponse;
import io.micronaut.security.authentication.provider.HttpRequestAuthenticationProvider;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.builder.RouteBuilder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tools of the MCP server run with the security context of the HTTP request that calls them, so that
 * the authorization policies of their routes apply.
 */
abstract class AbstractSecuredMcpServerTest {

    static final String SPEC = "SecuredMcpServerTest";

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    JsonMapper jsonMapper;

    @Test
    void theToolRunsWithTheAuthenticationOfTheRequest() throws IOException {
        Map<?, ?> result = call("alice", Map.of("city", "Paris"));

        assertEquals(false, result.get("isError"), String.valueOf(result));
        assertEquals("Sunny in Paris for alice", text(result));
    }

    @Test
    void theAuthorizationPolicyOfTheRouteRejectsUsersWithoutTheRole() throws IOException {
        Map<?, ?> result = call("bob", Map.of("city", "Paris"));

        assertEquals(true, result.get("isError"), String.valueOf(result));
    }

    private Map<?, ?> call(String user, Map<String, Object> arguments) throws IOException {
        Map<?, ?> response = rpc(user, "tools/call", Map.of("name", "forecast", "arguments", arguments));
        assertTrue(response.containsKey("result"), String.valueOf(response));
        return (Map<?, ?>) response.get("result");
    }

    private static String text(Map<?, ?> result) {
        return (String) ((Map<?, ?>) ((List<?>) result.get("content")).get(0)).get("text");
    }

    private Map<?, ?> rpc(String user, String method, Map<String, Object> params) throws IOException {
        Map<String, Object> request = Map.of("jsonrpc", "2.0", "id", 1, "method", method, "params", params);
        String response = client.toBlocking().retrieve(HttpRequest.POST("/mcp", jsonMapper.writeValueAsString(request))
            .basicAuth(user, "password")
            .contentType("application/json")
            .accept("application/json", "text/event-stream"));
        return jsonMapper.readValue(response, Map.class);
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Users<B> implements HttpRequestAuthenticationProvider<B> {

        @Override
        public AuthenticationResponse authenticate(@Nullable HttpRequest<B> request, AuthenticationRequest<String, String> authRequest) {
            if (!"password".equals(authRequest.getSecret())) {
                return AuthenticationResponse.failure(AuthenticationFailureReason.CREDENTIALS_DO_NOT_MATCH);
            }
            return switch (authRequest.getIdentity()) {
                case "alice" -> AuthenticationResponse.success("alice", List.of("ROLE_ADMIN"));
                case "bob" -> AuthenticationResponse.success("bob", List.of("ROLE_USER"));
                default -> AuthenticationResponse.failure(AuthenticationFailureReason.USER_NOT_FOUND);
            };
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Tools extends RouteBuilder {

        @Override
        public void configure() {
            getContext().getRegistry().bind("adminPolicy", new MicronautSecurityAuthorizationPolicy("ROLE_ADMIN"));

            from("ai-tool:forecast?tags=weather&description=The weather forecast of a city"
                + "&parameter.city=string&parameter.city.description=The city&parameter.city.required=true")
                .policy("adminPolicy")
                .process(exchange -> {
                    String user = io.micronaut.http.context.ServerRequestContext.currentRequest()
                        .flatMap(request -> request.getUserPrincipal())
                        .map(java.security.Principal::getName)
                        .orElse("nobody");
                    exchange.getMessage().setBody("Sunny in " + exchange.getMessage().getHeader("city") + " for " + user);
                });
        }
    }
}
