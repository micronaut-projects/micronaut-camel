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
package io.micronaut.camel.examples.fhirauthtx;

import io.micronaut.camel.test.MockEndpointsAndSkip;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.component.mock.MockEndpoint;
import org.hl7.fhir.dstu3.model.Bundle;
import org.hl7.fhir.dstu3.model.Patient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ports the {@code fhir-auth-tx} example of camel-spring-boot-examples.
 * <p>
 * The route is a Micronaut singleton. It catches {@code org.apache.http.ProtocolException} instead of the
 * httpclient5 {@code org.apache.hc.core5.http.ProtocolException}, as the HAPI FHIR client that camel-fhir
 * brings uses Apache HttpClient 4 and the example only added httpclient5 explicitly. The test sets the
 * {@code input} directory to a temporary directory, which JUnit deletes after the test, instead of
 * {@code target/work/fhir/testinput}, copies {@code patients.csv} from the classpath with {@code java.nio}
 * instead of commons-io, and also checks the bundle sent to FHIR, including the method and URL of each
 * transaction entry. The route sets the URL, which the original omits. As in the original,
 * {@code @MockEndpointsAndSkip("fhir*")} means no FHIR server is contacted. Unlike the original, whose error handlers mark the failures as handled, so that the file consumer took a failed file as consumed, the handlers only log, and a file that fails, such as a malformed one, is moved to {@code .error}. The actuator and server
 * settings were dropped.
 */
@MicronautTest(environments = "example-fhir-auth-tx")
@MockEndpointsAndSkip("fhir*")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MyCamelApplicationTest implements TestPropertyProvider {

    // static, so that JUnit creates it before Micronaut Test asks for the properties, and deletes it once
    // the application, and so the file consumer, has stopped
    @TempDir
    static Path input;

    @Inject
    CamelContext camelContext;

    @Override
    public Map<String, String> getProperties() {
        return Map.of("input", input.toString());
    }

    @Test
    void shouldPushConvertedHl7toFhir() throws Exception {
        MockEndpoint mock = camelContext.getEndpoint("mock:fhir:transaction/withBundle", MockEndpoint.class);
        mock.expectedMessageCount(1);

        try (InputStream patients = getClass().getResourceAsStream("/examples/fhir-auth-tx/data/patients.csv")) {
            Files.copy(patients, input.resolve("patients.csv"));
        }

        mock.assertIsSatisfied();

        Bundle bundle = mock.getReceivedExchanges().get(0).getIn().getBody(Bundle.class);
        assertEquals(2, bundle.getEntry().size());
        for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
            // a transaction entry needs both the method and the URL of its request
            assertEquals(Bundle.HTTPVerb.POST, entry.getRequest().getMethod());
            assertEquals("Patient", entry.getRequest().getUrl());
        }
        Patient bob = (Patient) bundle.getEntry().get(0).getResource();
        assertEquals("Bob", bob.getNameFirstRep().getGivenAsSingleString());
        assertEquals("Smith", bob.getNameFirstRep().getFamily());
    }

    @Test
    void movesAMalformedFileToTheErrorDirectory() throws Exception {
        // an unterminated quoted field, which the CSV data format rejects
        Files.writeString(input.resolve("broken.csv"), "1,\"Bob,Smith\n");

        Path failed = input.resolve(".error").resolve("broken.csv");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!Files.exists(failed) && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }

        assertTrue(Files.exists(failed), "the file was not moved to .error");
        // the success path of the file consumer moves the files it consumed to .camel
        assertFalse(Files.exists(input.resolve(".camel").resolve("broken.csv")));
    }
}
