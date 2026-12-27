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
package io.micronaut.camel.jms.connection;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.util.Toggleable;
import org.jspecify.annotations.Nullable;

/**
 * Configures which connection factory of Micronaut JMS the Camel JMS, Simple JMS and AMQP components are
 * given.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@ConfigurationProperties(CamelJmsConfiguration.PREFIX)
public class CamelJmsConfiguration implements Toggleable {

    /**
     * The prefix of the properties.
     */
    public static final String PREFIX = "micronaut.camel.jms";

    /**
     * The default of {@link #isEnabled()}.
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_ENABLED = true;

    /**
     * The default of {@link #isPooled()}.
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_POOLED = false;

    private boolean enabled = DEFAULT_ENABLED;
    private boolean pooled = DEFAULT_POOLED;
    private @Nullable String connectionFactory;

    /**
     * @return Whether the components are given a connection factory of Micronaut JMS
     */
    @Override
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Whether the Camel JMS, Simple JMS and AMQP components are given a connection factory of Micronaut JMS.
     * Default value ({@value #DEFAULT_ENABLED}).
     *
     * @param enabled Whether the components are given a connection factory
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * @return The name of the connection factory to use, or {@code null} for the only or primary one
     */
    public @Nullable String getConnectionFactory() {
        return connectionFactory;
    }

    /**
     * The name of the connection factory to use when there are several brokers, such as
     * activeMqArtemisConnectionFactory. For the AMQP component, the name of the Qpid JMS connection
     * factory to use when there are several.
     *
     * @param connectionFactory The name of the connection factory
     */
    public void setConnectionFactory(@Nullable String connectionFactory) {
        this.connectionFactory = connectionFactory;
    }

    /**
     * @return Whether to use the connection pool of Micronaut JMS
     */
    public boolean isPooled() {
        return pooled;
    }

    /**
     * Whether the JMS and Simple JMS components use the connection pool of Micronaut JMS, instead of the
     * connection factory of the JMS client. Default value ({@value #DEFAULT_POOLED}).
     *
     * @param pooled Whether to use the connection pool
     */
    public void setPooled(boolean pooled) {
        this.pooled = pooled;
    }
}
