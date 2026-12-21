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

import io.micronaut.context.ApplicationContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import org.apache.camel.component.ai.tool.AiToolParameterHelper;
import org.apache.camel.component.mcp.server.McpServerTool;
import org.apache.camel.component.mcp.server.McpToolCallHandler;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A tool that the MCP server fails to remove is removed again when the engine stops.
 */
class McpToolRemovalTest {

    @Test
    void aToolThatFailsToBeRemovedIsRemovedWhenTheEngineStops() throws Exception {
        Set<String> registered = new HashSet<>();
        AtomicInteger removals = new AtomicInteger();
        MicronautMcpServerEngine.ToolServer server = new MicronautMcpServerEngine.ToolServer(
            (tool, handler) -> registered.add(tool.name()),
            name -> {
                if (removals.incrementAndGet() == 1) {
                    throw new IllegalStateException("Server unavailable");
                }
                registered.remove(name);
            });
        try (ApplicationContext context = ApplicationContext.run()) {
            MicronautMcpServerEngine engine = new MicronautMcpServerEngine(context, mcpJsonMapper(context), server);
            engine.start();
            engine.toolAdded(tool("forecast"));

            // the route of the tool stops, and the server fails to remove it
            engine.toolRemoved("forecast");
            assertEquals(Set.of("forecast"), registered);
            assertEquals(Set.of("forecast"), engine.tools());

            engine.stop();
            assertEquals(Set.of(), registered, "the engine removes the tool again when it stops");
            assertEquals(Set.of(), engine.tools());
            assertEquals(2, removals.get());
        }
    }

    private static McpJsonMapper mcpJsonMapper(ApplicationContext context) {
        return context.findBean(McpJsonMapper.class).orElseThrow();
    }

    private static McpServerTool tool(String name) {
        return new McpServerTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return "The " + name;
            }

            @Override
            public String inputSchemaJson() {
                return null;
            }

            @Override
            public Map<String, AiToolParameterHelper.ParameterDef> parameters() {
                return Map.of();
            }

            @Override
            public McpToolCallHandler handler() {
                return arguments -> null;
            }
        };
    }
}
