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
package io.micronaut.camel.rabbitmq;

import com.rabbitmq.client.Address;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SpringRabbitAddressesTest {

    @Test
    void ipv6HostsAreInBrackets() {
        String addresses = SpringRabbitFactory.format(List.of(
            new Address("::1", 5672),
            new Address("rabbit.example.com", 5673),
            new Address("fe80::1"),
            new Address("[2001:db8::1]", 5674)));
        assertEquals("[::1]:5672,rabbit.example.com:5673,[fe80::1],[2001:db8::1]:5674", addresses);

        // the RabbitMQ client, with which Spring AMQP parses the addresses, reads them back
        Address[] parsed = Address.parseAddresses(addresses);
        assertEquals(new Address("[::1]", 5672), parsed[0]);
        assertEquals(new Address("rabbit.example.com", 5673), parsed[1]);
        assertEquals(new Address("[fe80::1]"), parsed[2]);
        assertEquals(new Address("[2001:db8::1]", 5674), parsed[3]);

        // it rejects IPv6 hosts without brackets
        assertThrows(IllegalArgumentException.class, () -> Address.parseAddresses("::1:5672,fe80::1"));
    }
}
