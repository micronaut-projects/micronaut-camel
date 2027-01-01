// tag::policies[]
import { MicronautSecurityAuthorizationPolicy } from "java:io.micronaut.camel.security";
import { Factory } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { AuthorizationPolicy } from "java:org.apache.camel.spi";

@Factory
export class SecurityPolicies {

    @Singleton
    @Named("adminPolicy") // <1>
    adminPolicy(): AuthorizationPolicy {
        return new MicronautSecurityAuthorizationPolicy("ROLE_ADMIN"); // <2>
    }
}
// end::policies[]
