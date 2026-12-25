import { Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { AuthenticationFailureReason, AuthenticationRequest, AuthenticationResponse } from "java:io.micronaut.security.authentication";
import { HttpRequestAuthenticationProvider } from "java:io.micronaut.security.authentication.provider";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest({ environments: ["docs-security"] })
export class AdminRoutesTest {

    @Inject @Client("/")
    private readonly client!: HttpClient;

    @Test
    async anonymousRequestsAreUnauthorized(): Promise<void> {
        Assertions.assertEquals(HttpStatus.UNAUTHORIZED, await this.rejection(HttpRequest.GET("/admin/stats")));
    }

    @Test
    async adminsAreAuthorized(): Promise<void> {
        const stats = await this.client.retrieve(HttpRequest.GET("/admin/stats").basicAuth("alice", "password"));

        Assertions.assertEquals('{"orders":42}', stats);
    }

    @Test
    async usersWithoutTheRoleAreForbidden(): Promise<void> {
        Assertions.assertEquals(HttpStatus.FORBIDDEN,
            await this.rejection(HttpRequest.GET("/admin/stats").basicAuth("bob", "password")));
    }

    private async rejection(request: HttpRequest<any>): Promise<HttpStatus | null> {
        try {
            await this.client.retrieve(request);
            return null;
        } catch (e) {
            return (e as HttpClientResponseException).getStatus();
        }
    }
}

@Singleton
@Requires({ env: "docs-security" })
export class Users implements HttpRequestAuthenticationProvider.Required<any> {

    authenticate(request: HttpRequest<any> | null, authRequest: AuthenticationRequest<string, string>): AuthenticationResponse {
        if (authRequest.getSecret() !== "password") {
            return AuthenticationResponse.failure(AuthenticationFailureReason.CREDENTIALS_DO_NOT_MATCH);
        }
        switch (authRequest.getIdentity()) {
            case "alice":
                return AuthenticationResponse.success("alice", ["ROLE_ADMIN"]);
            case "bob":
                return AuthenticationResponse.success("bob", ["ROLE_USER"]);
            default:
                return AuthenticationResponse.failure(AuthenticationFailureReason.USER_NOT_FOUND);
        }
    }
}
