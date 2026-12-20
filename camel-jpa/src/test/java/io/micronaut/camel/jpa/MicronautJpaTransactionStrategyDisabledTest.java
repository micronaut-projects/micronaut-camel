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
package io.micronaut.camel.jpa;

import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.apache.camel.CamelContext;
import org.apache.camel.component.jpa.JpaComponent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * {@code micronaut.camel.jpa.enabled=false} leaves the {@code jpa} component as Camel configures it.
 */
@MicronautTest(transactional = false)
@Property(name = "datasources.default.url", value = "jdbc:h2:mem:camelJpaDisabled;DB_CLOSE_DELAY=-1")
@Property(name = "datasources.default.username", value = "sa")
@Property(name = "datasources.default.password", value = "")
@Property(name = "datasources.default.driver-class-name", value = "org.h2.Driver")
@Property(name = "jpa.default.entity-scan.packages", value = "io.micronaut.camel.jpa")
@Property(name = "micronaut.camel.jpa.enabled", value = "false")
class MicronautJpaTransactionStrategyDisabledTest {

    @Inject
    CamelContext camelContext;

    @Test
    void componentKeepsTheDefaults() {
        JpaComponent component = camelContext.getComponent("jpa", JpaComponent.class);

        assertFalse(component.getTransactionStrategy() instanceof MicronautJpaTransactionStrategy);
        assertFalse(TransactionAwareEntityManagerFactory.isTransactionAware(component.getEntityManagerFactory()));
    }
}
