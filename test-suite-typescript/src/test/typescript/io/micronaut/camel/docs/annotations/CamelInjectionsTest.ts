import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { BeanInject, PropertyInject } from "java:org.apache.camel";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Greeter } from "../registry/Greeter";

// Camel's other injection annotations on the fields of a TypeScript bean
@Singleton
export class Greetings {

    @Inject @BeanInject("greeter")
    private readonly greeter!: Greeter;

    @Inject @PropertyInject("shop.welcome")
    private readonly welcome!: string;

    @Inject @PropertyInject({ value: "shop.farewell", defaultValue: "Bye" })
    private readonly farewell!: string;

    greet(name: string): string {
        return `${this.welcome}, ${this.greeter.greet(name)}. ${this.farewell}`;
    }
}

@MicronautTest
@Property({ name: "shop.welcome", value: "Welcome" })
export class CamelInjectionsTest {

    @Inject
    private readonly greetings!: Greetings;

    @Test
    beansAndPropertiesAreInjected(): void {
        Assertions.assertEquals("Welcome, Hi Fred. Bye", this.greetings.greet("Fred"));
    }
}
