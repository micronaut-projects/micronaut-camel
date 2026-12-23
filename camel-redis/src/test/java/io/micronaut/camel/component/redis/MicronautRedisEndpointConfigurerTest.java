package io.micronaut.camel.component.redis;

import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.ExchangePattern;
import org.apache.camel.support.LoggingExceptionHandler;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "redis.uri", value = "redis://localhost:1")
class MicronautRedisEndpointConfigurerTest {

    private final MicronautRedisEndpointConfigurer configurer = new MicronautRedisEndpointConfigurer();

    @Inject
    CamelContext camelContext;

    @Test
    void theOptionsOfAUriAreBound() {
        MicronautRedisEndpoint endpoint = camelContext.getEndpoint(
            "micronaut-redis:PSubscribe?channels=a,b.*&server=x&binary=true&concurrentConsumers=3&queueSize=7&exchangePattern=InOut",
            MicronautRedisEndpoint.class);

        assertEquals(RedisCommand.PSUBSCRIBE, endpoint.getCommand());
        assertEquals("a,b.*", endpoint.getChannels());
        assertEquals("x", endpoint.getServer());
        assertTrue(endpoint.isBinary());
        assertEquals(3, endpoint.getConcurrentConsumers());
        assertEquals(7, endpoint.getQueueSize());
        assertEquals(ExchangePattern.InOut, endpoint.getExchangePattern());
    }

    @Test
    void everyOptionIsSetAndRead() {
        MicronautRedisEndpoint endpoint = camelContext.getEndpoint("micronaut-redis:get", MicronautRedisEndpoint.class);
        Map<String, Object> values = Map.of(
            "binary", true, "bridgeErrorHandler", true, "channels", "c", "concurrentConsumers", 2,
            "exceptionHandler", new LoggingExceptionHandler(camelContext, getClass()), "exchangePattern", ExchangePattern.InOut,
            "key", "k", "lazyStartProducer", true, "queueSize", 5, "server", "s");
        assertEquals(configurer.getAllOptions(endpoint).size(), values.size());

        values.forEach((name, value) -> {
            assertTrue(configurer.configure(camelContext, endpoint, name, value, false), name);
            assertEquals(value, configurer.getOptionValue(endpoint, name, false), name);
            assertEquals(value, configurer.getOptionValue(endpoint, name.toUpperCase(), true), name);
            assertNull(configurer.getOptionValue(endpoint, name.toUpperCase(), false), name);
            assertEquals(configurer.getOptionType(name, false), configurer.getOptionType(name.toUpperCase(), true), name);
        });
        assertFalse(configurer.configure(camelContext, endpoint, "unknown", "x", true));
        assertFalse(configurer.configure(camelContext, endpoint, "KEY", "x", false));
        assertNull(configurer.getOptionType("unknown", true));
    }
}
