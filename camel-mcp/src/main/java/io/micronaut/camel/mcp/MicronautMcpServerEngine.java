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

import io.micronaut.context.BeanContext;
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.propagation.PropagatedContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpAsyncServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpStatelessAsyncServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.camel.CamelContext;
import org.apache.camel.component.ai.tool.AiToolAnnotations;
import org.apache.camel.component.mcp.server.McpServerEngine;
import org.apache.camel.component.mcp.server.McpServerInfo;
import org.apache.camel.component.mcp.server.McpServerTool;
import org.apache.camel.component.mcp.server.McpToolCallResult;
import org.apache.camel.support.service.ServiceSupport;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The Camel {@link McpServerEngine} that publishes the {@code ai-tool} routes selected by
 * {@code camel.server.mcp-tags} as tools of the Micronaut MCP server, the role of camel-spring-boot's
 * {@code SpringAiMcpServerEngine}. It adds the tools to the MCP server bean of micronaut-mcp: the stateless
 * server of the HTTP transport, or the server of the STDIO transport, synchronous or reactive.
 *
 * <p>A tool call runs with the {@link PropagatedContext} of the MCP request, such as the HTTP request and its
 * authentication, so that the authorization policies of the route apply. A call that fails is an error result
 * with a generic message. The tools are removed from the server when the engine stops.</p>
 *
 * <p>The Micronaut MCP server owns the serving configuration ({@code micronaut.mcp.server.*}): the
 * {@code camel.server.mcp-path} and {@code camel.server.mcp-server-name} options do not apply.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
public class MicronautMcpServerEngine extends ServiceSupport implements McpServerEngine {

    private static final Logger LOG = LoggerFactory.getLogger(MicronautMcpServerEngine.class);

    private static final String EMPTY_OBJECT_SCHEMA = """
        {"type": "object", "properties": {}, "additionalProperties": false}
        """;

    private static final String EXECUTION_ERROR = "Tool execution failed";

    /**
     * The longest time to wait for a reactive MCP server to add or remove a tool.
     */
    private static final Duration OPERATION_TIMEOUT = Duration.ofSeconds(30);

    private final BeanContext beanContext;
    private final McpJsonMapper jsonMapper;
    private final Set<String> tools = ConcurrentHashMap.newKeySet();
    private @Nullable CamelContext camelContext;
    private final AtomicReference<@Nullable ToolServer> server = new AtomicReference<>();

    /**
     * @param beanContext The bean context, to find the MCP server
     * @param jsonMapper  The JSON mapper of the MCP server, to read the input schemas of the tools
     */
    public MicronautMcpServerEngine(BeanContext beanContext, McpJsonMapper jsonMapper) {
        this.beanContext = beanContext;
        this.jsonMapper = jsonMapper;
    }

    /**
     * @param beanContext The bean context
     * @param jsonMapper  The JSON mapper of the MCP server
     * @param server      The MCP server to add the tools to
     */
    MicronautMcpServerEngine(BeanContext beanContext, McpJsonMapper jsonMapper, ToolServer server) {
        this(beanContext, jsonMapper);
        this.server.set(server);
    }

    @Override
    public @Nullable CamelContext getCamelContext() {
        return camelContext;
    }

    @Override
    public void setCamelContext(CamelContext camelContext) {
        this.camelContext = camelContext;
    }

    @Override
    public void initialize(McpServerInfo info) {
        LOG.debug("Micronaut MCP server engine initialized; micronaut.mcp.server.* configures the server, not {}", info);
    }

    @Override
    protected void doStart() throws Exception {
        server();
    }

    @Override
    protected void doStop() throws Exception {
        ToolServer current = server.get();
        if (current != null) {
            for (String name : Set.copyOf(tools)) {
                if (removeQuietly(current, name)) {
                    tools.remove(name);
                }
            }
        }
    }

    @Override
    public void toolAdded(McpServerTool tool) {
        String name = tool.name();
        String schema = tool.inputSchemaJson();
        McpSchema.Tool.Builder builder = McpSchema.Tool.builder()
            .name(name)
            .description(tool.description())
            .inputSchema(jsonMapper, schema == null || schema.isBlank() ? EMPTY_OBJECT_SCHEMA : schema);
        applyAnnotations(builder, tool.annotations());
        server().add(builder.build(), arguments -> call(tool, arguments));
        tools.add(name);
        LOG.debug("MCP tool added: {}", name);
    }

    @Override
    public void toolRemoved(String toolName) {
        // a tool that the server fails to remove stays known, so that the engine tries again when it stops
        if (removeQuietly(server(), toolName)) {
            tools.remove(toolName);
        }
    }

    /**
     * @return The names of the tools that the engine added and has not removed from the server
     */
    Set<String> tools() {
        return Set.copyOf(tools);
    }

    private static boolean removeQuietly(ToolServer server, String toolName) {
        try {
            server.remove(toolName);
            LOG.debug("MCP tool removed: {}", toolName);
            return true;
        } catch (Exception e) {
            LOG.warn("Failed to remove MCP tool {}: {}", toolName, e.getMessage(), e);
            return false;
        }
    }

    private static McpSchema.CallToolResult call(McpServerTool tool, @Nullable Map<String, Object> arguments) {
        McpToolCallResult result;
        try {
            result = tool.handler().call(arguments != null ? arguments : Map.of());
        } catch (Exception e) {
            // the message of an exception may reveal internals to the client
            LOG.warn("MCP tool {} failed", tool.name(), e);
            return McpSchema.CallToolResult.builder().addTextContent(EXECUTION_ERROR).isError(true).build();
        }
        if (result == null) {
            return McpSchema.CallToolResult.builder().addTextContent(EXECUTION_ERROR).isError(true).build();
        }
        return McpSchema.CallToolResult.builder()
            .addTextContent(result.text() != null ? result.text() : "")
            .isError(result.isError())
            .build();
    }

    private ToolServer server() {
        ToolServer result = server.get();
        if (result == null) {
            result = resolveServer();
            server.set(result);
        }
        return result;
    }

    private ToolServer resolveServer() {
        var statelessSync = beanContext.findBean(McpStatelessSyncServer.class);
        if (statelessSync.isPresent()) {
            McpStatelessSyncServer s = statelessSync.get();
            return new ToolServer(
                (tool, handler) -> s.addTool(McpStatelessServerFeatures.SyncToolSpecification.builder()
                    .tool(tool).callHandler((context, request) -> handler.apply(request.arguments())).build()),
                s::removeTool);
        }
        var sync = beanContext.findBean(McpSyncServer.class);
        if (sync.isPresent()) {
            McpSyncServer s = sync.get();
            return new ToolServer(
                (tool, handler) -> s.addTool(McpServerFeatures.SyncToolSpecification.builder()
                    .tool(tool).callHandler((exchange, request) -> handler.apply(request.arguments())).build()),
                s::removeTool);
        }
        var statelessAsync = beanContext.findBean(McpStatelessAsyncServer.class);
        if (statelessAsync.isPresent()) {
            McpStatelessAsyncServer s = statelessAsync.get();
            return new ToolServer(
                (tool, handler) -> s.addTool(McpStatelessServerFeatures.AsyncToolSpecification.builder()
                    .tool(tool).callHandler((context, request) -> blocking(handler, request)).build()).block(OPERATION_TIMEOUT),
                name -> s.removeTool(name).block(OPERATION_TIMEOUT));
        }
        var async = beanContext.findBean(McpAsyncServer.class);
        if (async.isPresent()) {
            McpAsyncServer s = async.get();
            return new ToolServer(
                (tool, handler) -> s.addTool(McpServerFeatures.AsyncToolSpecification.builder()
                    .tool(tool).callHandler((exchange, request) -> blocking(handler, request)).build()).block(OPERATION_TIMEOUT),
                name -> s.removeTool(name).block(OPERATION_TIMEOUT));
        }
        throw new IllegalStateException("No Micronaut MCP server: add micronaut-mcp-server-java-sdk and enable micronaut.mcp.server");
    }

    private static Mono<McpSchema.CallToolResult> blocking(Function<@Nullable Map<String, Object>, McpSchema.CallToolResult> handler,
                                                           McpSchema.CallToolRequest request) {
        PropagatedContext caller = PropagatedContext.getOrEmpty();
        // Camel runs the route of the tool on the calling thread, until the tool timeout: not on an event loop, and
        // with the propagated context of the request, from the Reactor context or the thread that called the handler
        return Mono.deferContextual(view -> {
            PropagatedContext context = ReactorPropagation.findPropagatedContext(view).orElse(caller);
            return Mono.fromCallable(() -> context.propagate(() -> handler.apply(request.arguments())))
                .subscribeOn(Schedulers.boundedElastic());
        });
    }

    /**
     * Maps the ai-tool hints: the title to the title of the tool, and the boolean hints to the tool annotations.
     */
    private static void applyAnnotations(McpSchema.Tool.Builder builder, @Nullable AiToolAnnotations annotations) {
        if (annotations == null) {
            return;
        }
        if (annotations.title() != null) {
            builder.title(annotations.title());
        }
        if (annotations.readOnlyHint() == null && annotations.destructiveHint() == null
            && annotations.idempotentHint() == null && annotations.openWorldHint() == null) {
            return;
        }
        builder.annotations(McpSchema.ToolAnnotations.builder()
            .readOnlyHint(annotations.readOnlyHint())
            .destructiveHint(annotations.destructiveHint())
            .idempotentHint(annotations.idempotentHint())
            .openWorldHint(annotations.openWorldHint())
            .build());
    }

    /**
     * Adds and removes the tools of one kind of MCP server.
     *
     * @param adder   Adds a tool with its handler
     * @param remover Removes a tool by name
     */
    record ToolServer(ToolAdder adder, Consumer<String> remover) {

        void add(McpSchema.Tool tool, Function<@Nullable Map<String, Object>, McpSchema.CallToolResult> handler) {
            adder.add(tool, handler);
        }

        void remove(String name) {
            remover.accept(name);
        }
    }

    /**
     * Adds a tool to an MCP server.
     */
    @FunctionalInterface
    interface ToolAdder {
        void add(McpSchema.Tool tool, Function<@Nullable Map<String, Object>, McpSchema.CallToolResult> handler);
    }
}
