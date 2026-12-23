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
package io.micronaut.camel.jdbc;

import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.camel.registry.CamelInternal;
import io.micronaut.core.annotation.Internal;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Implements the methods of a {@link CurrentConnection} with the ones of its connection.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Singleton
@InterceptorBean(CurrentConnectionAdvice.class)
@CamelInternal
@Internal
final class CurrentConnectionInterceptor implements MethodInterceptor<Connection, Object> {

    @Override
    public @Nullable Object intercept(MethodInvocationContext<Connection, Object> context) {
        CurrentConnection handle = (CurrentConnection) context.getTarget();
        Connection connection;
        try {
            connection = handle.openConnection();
        } catch (SQLException e) {
            throw sneakyThrow(e);
        }
        Object result = context.getExecutableMethod().invoke(connection, context.getParameterValues());
        if (result instanceof Statement statement) {
            handle.addStatement(statement);
        }
        return result;
    }

    // the intercepted methods declare it, unlike this interceptor
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> RuntimeException sneakyThrow(Throwable e) throws E {
        throw (E) e;
    }
}
