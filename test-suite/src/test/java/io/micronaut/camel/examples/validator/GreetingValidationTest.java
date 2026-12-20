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
package io.micronaut.camel.examples.validator;

import io.micronaut.camel.test.UseAdviceWith;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.CamelExecutionException;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.ValidationException;
import org.apache.camel.builder.AdviceWith;
import org.apache.camel.model.TransformDefinition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Checks that the route of the {@code validator} example validates its output: with the route advised to
 * start from a direct endpoint, the greeting of the bean passes the validator, and any other greeting
 * fails with a {@link ValidationException}.
 */
@MicronautTest(environments = "example-validator")
@UseAdviceWith
class GreetingValidationTest {

    @Inject
    CamelContext camelContext;

    @Inject
    ProducerTemplate producerTemplate;

    @Test
    void anInvalidGreetingFailsTheValidation() throws Exception {
        AdviceWith.adviceWith(camelContext, "hello", route -> {
            route.replaceFromWith("direct:hello");
            // the route outputs the body it is sent, rather than the greeting of the bean
            route.weaveByType(TransformDefinition.class).remove();
        });
        camelContext.start();

        assertEquals("Hello World", producerTemplate.requestBody("direct:hello", "Hello World"));

        CamelExecutionException failure = assertThrows(CamelExecutionException.class,
            () -> producerTemplate.requestBody("direct:hello", "Bonjour"));
        assertInstanceOf(ValidationException.class, failure.getCause());
    }
}
