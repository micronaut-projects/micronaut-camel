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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.apache.camel.spi.ThreadPoolFactory;
import org.apache.camel.spi.ThreadPoolProfile;
import org.apache.camel.util.concurrent.CamelThreadFactory;

import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Decorates the {@link ThreadPoolFactory} of Camel so that the thread pool on which Camel's MCP server bridge
 * runs the routes of the tools, {@value #TOOL_CALL_POOL}, runs each call with the {@link PropagatedContext} of
 * the MCP request, such as the HTTP request and its authentication. The other thread pools are those of the
 * decorated factory.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class ToolCallThreadPoolFactory implements ThreadPoolFactory {

    /**
     * The name of the thread pool of the tool calls of {@code McpServerBridge}.
     */
    static final String TOOL_CALL_POOL = "McpServerToolCall";

    private final ThreadPoolFactory delegate;

    /**
     * @param delegate The factory of the thread pools
     */
    ToolCallThreadPoolFactory(ThreadPoolFactory delegate) {
        this.delegate = delegate;
    }

    @Override
    public ExecutorService newCachedThreadPool(ThreadFactory threadFactory) {
        ExecutorService pool = delegate.newCachedThreadPool(threadFactory);
        if (threadFactory instanceof CamelThreadFactory camel && TOOL_CALL_POOL.equals(camel.getName())) {
            return new PropagatingExecutorService(pool);
        }
        return pool;
    }

    @Override
    public ExecutorService newThreadPool(ThreadPoolProfile profile, ThreadFactory threadFactory) {
        return delegate.newThreadPool(profile, threadFactory);
    }

    @Override
    public ScheduledExecutorService newScheduledThreadPool(ThreadPoolProfile profile, ThreadFactory threadFactory) {
        return delegate.newScheduledThreadPool(profile, threadFactory);
    }

    /**
     * Runs the tasks with the propagated context of the thread that submits them.
     */
    private static final class PropagatingExecutorService extends AbstractExecutorService {

        private final ExecutorService delegate;

        PropagatingExecutorService(ExecutorService delegate) {
            this.delegate = delegate;
        }

        @Override
        public void execute(Runnable command) {
            delegate.execute(PropagatedContext.wrapCurrent(command));
        }

        @Override
        public void shutdown() {
            delegate.shutdown();
        }

        @Override
        public List<Runnable> shutdownNow() {
            return delegate.shutdownNow();
        }

        @Override
        public boolean isShutdown() {
            return delegate.isShutdown();
        }

        @Override
        public boolean isTerminated() {
            return delegate.isTerminated();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return delegate.awaitTermination(timeout, unit);
        }

        @Override
        public String toString() {
            return "Propagating[" + delegate + "]";
        }
    }
}
