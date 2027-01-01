import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest({ environments: ["docs-mcp"] })
export class WeatherToolsTest {

    @Inject @Client("/")
    private readonly client!: HttpClient;

    @Test
    async mcpClientsCallTheTool(): Promise<void> {
        const tools = await this.rpc("tools/list", {});
        Assertions.assertEquals("forecast", tools.tools[0].name);

        const result = await this.rpc("tools/call", { name: "forecast", arguments: { city: "Lisbon" } });
        Assertions.assertEquals("Sunny in Lisbon", result.content[0].text);
    }

    private async rpc(method: string, params: object): Promise<any> {
        const request = JSON.stringify({ jsonrpc: "2.0", id: 1, method, params });
        const response = await this.client.retrieve(HttpRequest.POST("/mcp", request)
            .contentType("application/json")
            .accept("application/json", "text/event-stream"));
        return JSON.parse(response!).result;
    }
}
