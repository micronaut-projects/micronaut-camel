// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { RouteBuilder } from "java:org.apache.camel.builder";

@Singleton
export class WeatherTools extends RouteBuilder {

    configure(): void {
        this.from("ai-tool:forecast?tags=weather" // <1>
                + "&description=Returns the weather forecast of a city"
                + "&parameter.city=string&parameter.city.description=The city&parameter.city.required=true")
            .setBody(this.simple("Sunny in ${header.city}")); // <2>
    }
}
// end::routes[]
