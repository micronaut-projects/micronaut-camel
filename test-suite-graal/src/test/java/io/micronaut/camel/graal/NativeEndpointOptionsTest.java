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
package io.micronaut.camel.graal;

import io.micronaut.context.annotation.Property;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.Exchange;
import org.apache.camel.FluentProducerTemplate;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The options of the {@code micronaut-http} and {@code object-storage} endpoints are bound in a native image, where
 * Camel cannot bind them by reflection.
 */
@MicronautTest
@Property(name = "micronaut.object-storage.local.files.path", value = "build/tmp/native-object-storage")
class NativeEndpointOptionsTest {

    @Inject
    FluentProducerTemplate producer;

    @Inject
    EmbeddedServer server;

    @Test
    void theOptionsOfTheHttpEndpointsAreBound() {
        // throwExceptionOnFailure=false: the error response is the reply rather than an exception
        Exchange exchange = producer.to("micronaut-http:" + server.getURL() + "/native/missing?throwExceptionOnFailure=false&httpMethod=GET")
            .send();

        assertNull(exchange.getException());
        assertEquals(404, exchange.getMessage().getHeader(Exchange.HTTP_RESPONSE_CODE));
    }

    @Test
    void theOptionsOfTheObjectStorageEndpointsAreBound() {
        Exchange upload = producer.to("object-storage:files?key=native/greeting.txt").withBody("Hello native").send();
        assertNull(upload.getException());

        Exchange retrieved = producer.to("object-storage:files?operation=get&key=native/greeting.txt").send();

        assertNull(retrieved.getException());
        assertEquals("Hello native", new String(retrieved.getMessage().getBody(byte[].class), StandardCharsets.UTF_8));
    }
}
