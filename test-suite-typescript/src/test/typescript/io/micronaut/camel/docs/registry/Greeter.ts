// tag::bean[]
import { Named, Singleton } from "java:jakarta.inject";

@Singleton
@Named("greeter") // <1>
export class Greeter {

    greet(name: string): string {
        return "Hi " + name;
    }
}
// end::bean[]
