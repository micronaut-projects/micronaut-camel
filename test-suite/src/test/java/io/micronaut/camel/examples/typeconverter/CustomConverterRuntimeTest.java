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
package io.micronaut.camel.examples.typeconverter;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Ports the {@code type-converter} example of camel-spring-boot-examples.
 * <p>
 * The route is a Micronaut singleton. The type converter loader that the Camel Maven plugin generates for
 * {@link CustomGeneratedConverter} is copied from the example, with its
 * {@code META-INF/services/org/apache/camel/TypeConverterLoader} file, and Camel loads it on startup: see
 * {@link CustomConverterLoaderTest}. The Camel 2.x {@code META-INF/services/org/apache/camel/TypeConverter}
 * file was dropped. The runtime converter converts from {@code String} rather than {@code byte[]}, which the
 * generated loader converts, so that the test shows the conversion only works once it is registered.
 */
@MicronautTest(environments = "example-type-converter")
public class CustomConverterRuntimeTest {

	@Inject
	CamelContext context;

	private ProducerTemplate producerTemplate;

	@BeforeEach
	public void setup() {
		producerTemplate = context.createProducerTemplate();
	}

	@Test
	public void testCustomConverter() {
// 		Camel 3.x option : Generating Type Converter Loader class
// 		Requires  TypeConverterLoader file in /META-INF/services/org/apache/camel/
		// the runtime converter converts text, which the generated loader, for byte[], does not
		String data = "John Doe 22";
		assertNull(context.getTypeConverter().tryConvertTo(Person.class, data), "no converter before registration");

		context.getTypeConverterRegistry().addTypeConverters(new CustomRuntimeConverter());

		final Person abc = producerTemplate.requestBody("direct:convert1", data, Person.class);

		assertNotNull(abc);

		assertEquals("John", abc.getFirstName());
		assertEquals("Doe", abc.getLastName());
		assertEquals(22, abc.getAge());
	}

}
