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
package io.runtime.orchestrator.outbox;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.command.OwnerCommandIdempotency;
import io.runtime.orchestrator.event.EventInboxStore;
import io.runtime.orchestrator.event.EventSubscriptionGroup;
import io.runtime.orchestrator.event.EventSubscriptionTransport;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.plugin.TestPluginRuntimes;

/** A relay whose host keeps no command records would consume no command, so the host does not start (D375). */
class RelayNeedsCommandRecordsTest {

    @Test
    void aHostWithoutCommandRecordsDoesNotStart() {
        try (AnnotationConfigApplicationContext host = host()) {
            Throwable refused = assertThrows(RuntimeException.class, host::refresh);
            while (refused.getCause() != null) {
                refused = refused.getCause();
            }

            assertTrue(refused.getMessage().endsWith("inboxes and the providers' command records"),
                refused.getMessage());
        }
    }

    @Test
    void aHostWithThemStartsItsSubscriptions() {
        try (AnnotationConfigApplicationContext host = host()) {
            host.registerBean(OwnerCommandIdempotency.class, () -> mock(OwnerCommandIdempotency.class));
            host.refresh();

            assertTrue(host.getBean(EventSubscriptionGroup.class).isRunning());
        }
    }

    /** A host with a relay, the plugin runtime, owner persistence and inboxes. */
    private static AnnotationConfigApplicationContext host() {
        AnnotationConfigApplicationContext host = new AnnotationConfigApplicationContext();
        host.getEnvironment().getPropertySources().addFirst(new MapPropertySource("relay", Map.of(
            "brix.outbox.relay.enabled", "true",
            "brix.outbox.relay.owner", "test-host")));
        host.registerBean(OutboxStoreRegistry.class, () -> Map::of);
        host.registerBean(OutboxTransport.class, () -> message -> {
        });
        host.registerBean(EventSubscriptionTransport.class, () -> mock(EventSubscriptionTransport.class));
        host.registerBean(PluginRuntimeManager.class, () -> TestPluginRuntimes.manager(List::of,
            plugin -> Optional.empty(), new DefaultCapabilityRegistry(), List.of()));
        host.registerBean(OwnerPersistenceProvider.class, OwnerPersistenceProvider::none);
        host.registerBean(EventInboxStore.class, () -> mock(EventInboxStore.class));
        host.register(OutboxRelayAutoConfiguration.class);
        return host;
    }
}
