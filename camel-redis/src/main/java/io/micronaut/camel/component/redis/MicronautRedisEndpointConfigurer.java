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
package io.micronaut.camel.component.redis;

import io.micronaut.core.annotation.Internal;
import org.apache.camel.CamelContext;
import org.apache.camel.ExchangePattern;
import org.apache.camel.spi.ExceptionHandler;
import org.apache.camel.spi.ExtendedPropertyConfigurerGetter;
import org.apache.camel.spi.GeneratedPropertyConfigurer;
import org.apache.camel.support.component.PropertyConfigurerSupport;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Map;

/**
 * Binds the options of a {@code micronaut-redis} endpoint without reflection, so that they also apply in a native
 * image, as the configurers that Camel generates for its own components bind theirs. The component returns it from
 * {@link MicronautRedisComponent#getEndpointPropertyConfigurer()}.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class MicronautRedisEndpointConfigurer extends PropertyConfigurerSupport
    implements GeneratedPropertyConfigurer, ExtendedPropertyConfigurerGetter {

    private static final Map<String, Object> OPTIONS = Map.of(
        "Binary", boolean.class,
        "BridgeErrorHandler", boolean.class,
        "Channels", String.class,
        "ConcurrentConsumers", int.class,
        "ExceptionHandler", ExceptionHandler.class,
        "ExchangePattern", ExchangePattern.class,
        "Key", String.class,
        "LazyStartProducer", boolean.class,
        "QueueSize", int.class,
        "Server", String.class);

    @Override
    public boolean configure(CamelContext camelContext, Object obj, String name, Object value, boolean ignoreCase) {
        MicronautRedisEndpoint target = (MicronautRedisEndpoint) obj;
        switch (key(name, ignoreCase)) {
            case "binary" -> target.setBinary(property(camelContext, boolean.class, value));
            case "bridgeerrorhandler" -> target.setBridgeErrorHandler(property(camelContext, boolean.class, value));
            case "channels" -> target.setChannels(property(camelContext, String.class, value));
            case "concurrentconsumers" -> target.setConcurrentConsumers(property(camelContext, int.class, value));
            case "exceptionhandler" -> target.setExceptionHandler(property(camelContext, ExceptionHandler.class, value));
            case "exchangepattern" -> target.setExchangePattern(property(camelContext, ExchangePattern.class, value));
            case "key" -> target.setKey(property(camelContext, String.class, value));
            case "lazystartproducer" -> target.setLazyStartProducer(property(camelContext, boolean.class, value));
            case "queuesize" -> target.setQueueSize(property(camelContext, int.class, value));
            case "server" -> target.setServer(property(camelContext, String.class, value));
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public Map<String, Object> getAllOptions(Object target) {
        return OPTIONS;
    }

    @Override
    public @Nullable Class<?> getOptionType(String name, boolean ignoreCase) {
        String key = key(name, ignoreCase);
        return OPTIONS.entrySet().stream()
            .filter(option -> key(option.getKey(), true).equals(key))
            .map(option -> (Class<?>) option.getValue())
            .findFirst()
            .orElse(null);
    }

    @Override
    public @Nullable Object getOptionValue(Object obj, String name, boolean ignoreCase) {
        MicronautRedisEndpoint target = (MicronautRedisEndpoint) obj;
        return switch (key(name, ignoreCase)) {
            case "binary" -> target.isBinary();
            case "bridgeerrorhandler" -> target.isBridgeErrorHandler();
            case "channels" -> target.getChannels();
            case "concurrentconsumers" -> target.getConcurrentConsumers();
            case "exceptionhandler" -> target.getExceptionHandler();
            case "exchangepattern" -> target.getExchangePattern();
            case "key" -> target.getKey();
            case "lazystartproducer" -> target.isLazyStartProducer();
            case "queuesize" -> target.getQueueSize();
            case "server" -> target.getServer();
            default -> null;
        };
    }

    /**
     * @return The key of an option name: any case of the name when the case is ignored, otherwise only the exact name
     * of an option, in camel case or as {@link #getAllOptions(Object)} lists it; another name has none
     */
    private static String key(String name, boolean ignoreCase) {
        String key = name.toLowerCase(Locale.ROOT);
        if (ignoreCase) {
            return key;
        }
        for (String option : OPTIONS.keySet()) {
            if (option.equals(name) || (Character.toLowerCase(option.charAt(0)) + option.substring(1)).equals(name)) {
                return key;
            }
        }
        return "";
    }
}
