/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.command.CommandProviders;
import io.runtime.orchestrator.command.OwnerCommandIdempotency;
import io.runtime.orchestrator.outbox.OutboxMessageStore;

/**
 * What the messages are kept in says itself what it does (convergence list 45x-7). A default that did nothing let a
 * store lose a wait, an outcome or a cleaning without a word (root BRX-RS-MESSAGE-014, MESSAGE-026, MESSAGE-028).
 */
class MessagingPortsTest {

    @Test
    void noStoreInheritsAMethodThatDoesNothing() {
        List<String> inherited = Stream.of(OutboxMessageStore.class, EventInboxStore.class,
                OwnerCommandIdempotency.class, CommandProviders.class)
            .flatMap(port -> Stream.of(port.getDeclaredMethods())
                .filter(Method::isDefault).map(method -> port.getSimpleName() + "." + method.getName()))
            .sorted().toList();

        assertEquals(List.of(), inherited);
    }
}
