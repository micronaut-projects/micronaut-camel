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
package io.micronaut.camel.kafka;

import org.apache.camel.CamelContext;
import org.apache.camel.component.kafka.KafkaConfiguration;
import org.apache.camel.component.kafka.KafkaEndpoint;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Computes the properties of the producers of Kafka endpoints, as Camel does.
 */
final class KafkaEndpoints {

    private KafkaEndpoints() {
    }

    static Properties producerProperties(CamelContext camelContext, String uri) {
        KafkaEndpoint endpoint = camelContext.getEndpoint(uri, KafkaEndpoint.class);
        Properties camelProperties = endpoint.getConfiguration().createProducerProperties();
        camelProperties.put("bootstrap.servers", endpoint.getConfiguration().getBrokers());
        Properties defaults = new KafkaConfiguration().createProducerProperties();
        Object factory = endpoint.getKafkaClientFactory() != null
            ? endpoint.getKafkaClientFactory()
            : endpoint.getComponent().getKafkaClientFactory();
        return assertInstanceOf(MicronautKafkaClientFactory.class, factory).merge(camelProperties, defaults);
    }
}
