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

import org.apache.camel.Converter;
import org.apache.camel.TypeConverters;

// registered by the test at runtime: without @Converter on the class, the micronaut-camel annotation processor
// generates no loader for it, and Camel finds its @Converter methods when the test adds it
public class CustomRuntimeConverter implements TypeConverters {

	@Converter
	public Person toPerson(String data) {
		final String[] splitData = data.split(" ");
		final String firstName = splitData[0];
		final String lastName = splitData[1];
		int age = Integer.parseInt(splitData[2]);

		return new Person(firstName, lastName, age);
	}

}
