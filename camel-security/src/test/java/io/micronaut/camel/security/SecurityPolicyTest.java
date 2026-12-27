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
package io.micronaut.camel.security;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.security.authentication.AuthenticationFailureReason;
import io.micronaut.security.authentication.AuthenticationRequest;
import io.micronaut.security.authentication.AuthenticationResponse;
import io.micronaut.security.authentication.provider.HttpRequestAuthenticationProvider;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.camel.builder.RouteBuilder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Platform-http routes protected by the policy, where the security filter lets anonymous requests through,
 * responds with 401 without an authentication and 403 without the role, instead of 500.
 */
@MicronautTest
@Property(name = "spec.name", value = "SecurityPolicyTest")
@Property(name = "micronaut.security.intercept-url-map[0].pattern", value = "/**")
@Property(name = "micronaut.security.intercept-url-map[0].access[0]", value = "isAnonymous()")
class SecurityPolicyTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void anonymousRequestsAreUnauthorized() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.GET("/reports")));

        assertEquals(HttpStatus.UNAUTHORIZED, e.getStatus());
    }

    @Test
    void usersWithoutTheRoleAreForbidden() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.GET("/reports").basicAuth("bob", "password")));

        assertEquals(HttpStatus.FORBIDDEN, e.getStatus());
    }

    @Test
    void usersWithTheRoleAreAuthorized() {
        assertEquals("reports", client.toBlocking().retrieve(HttpRequest.GET("/reports").basicAuth("alice", "password")));
    }

    @Test
    void allTheRolesAreRequiredWhenTheyAllAre() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.GET("/audit").basicAuth("dave", "password")));

        assertEquals(HttpStatus.FORBIDDEN, e.getStatus(), "one of the two roles");
        assertEquals("audit", client.toBlocking().retrieve(HttpRequest.GET("/audit").basicAuth("carol", "password")));
    }

    @Test
    void anyOfTheRolesIsEnoughByDefault() {
        assertEquals("summary", client.toBlocking().retrieve(HttpRequest.GET("/summary").basicAuth("dave", "password")));
        assertEquals("summary", client.toBlocking().retrieve(HttpRequest.GET("/summary").basicAuth("carol", "password")));

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.GET("/summary").basicAuth("bob", "password")));

        assertEquals(HttpStatus.FORBIDDEN, e.getStatus(), "none of the roles");
    }

    @Test
    void theRolesAreReplacedAtOnce() {
        MicronautSecurityAuthorizationPolicy policy = new MicronautSecurityAuthorizationPolicy("ROLE_A, ROLE_B");
        Set<String> before = policy.getRoles();

        policy.setRoles("ROLE_C");

        assertEquals(Set.of("ROLE_A", "ROLE_B"), before, "a previous view is not changed");
        assertEquals(Set.of("ROLE_C"), policy.getRoles());
        assertThrows(UnsupportedOperationException.class, () -> policy.getRoles().add("ROLE_D"));
    }

    @Singleton
    @Requires(property = "spec.name", value = "SecurityPolicyTest")
    static class Users<B> implements HttpRequestAuthenticationProvider<B> {

        @Override
        public AuthenticationResponse authenticate(@Nullable HttpRequest<B> request, AuthenticationRequest<String, String> authRequest) {
            if (!"password".equals(authRequest.getSecret())) {
                return AuthenticationResponse.failure(AuthenticationFailureReason.CREDENTIALS_DO_NOT_MATCH);
            }
            return switch (authRequest.getIdentity()) {
                case "alice" -> AuthenticationResponse.success("alice", List.of("ROLE_ADMIN"));
                case "bob" -> AuthenticationResponse.success("bob", List.of("ROLE_USER"));
                case "carol" -> AuthenticationResponse.success("carol", List.of("ROLE_REPORTS", "ROLE_AUDIT"));
                case "dave" -> AuthenticationResponse.success("dave", List.of("ROLE_REPORTS"));
                default -> AuthenticationResponse.failure(AuthenticationFailureReason.USER_NOT_FOUND);
            };
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "SecurityPolicyTest")
    static class Routes extends RouteBuilder {

        @Override
        public void configure() {
            from("platform-http:/reports?muteException=true")
                .policy(new MicronautSecurityAuthorizationPolicy("ROLE_ADMIN"))
                .setBody(constant("reports"));

            MicronautSecurityAuthorizationPolicy allRoles = new MicronautSecurityAuthorizationPolicy("ROLE_REPORTS", "ROLE_AUDIT");
            allRoles.setAllRolesRequired(true);
            from("platform-http:/audit?muteException=true")
                .policy(allRoles)
                .setBody(constant("audit"));

            from("platform-http:/summary?muteException=true")
                .policy(new MicronautSecurityAuthorizationPolicy("ROLE_REPORTS", "ROLE_AUDIT"))
                .setBody(constant("summary"));
        }
    }
}
