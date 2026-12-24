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
package io.runtime.orchestrator.plugin;

import static io.runtime.orchestrator.plugin.TestPluginRuntimes.start;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.runtime.sdk.event.EventReliability;
import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.BrixPlugin;
import io.runtime.sdk.plugin.PluginBootstrapContext;
import io.runtime.sdk.plugin.PluginContext;
import io.runtime.sdk.plugin.PluginLifecycleState;

/** A host without a relay would leave a plugin's messages lying, so it does not run the plugin and says why (D375). */
class MessagesNeedARelayTest {

    static Stream<Arguments> messages() {
        return Stream.of(
            Arguments.of("publishes a STANDARD event", "OrderPlaced", plugin().eventPublication(
                new PluginRuntimeDescriptor.EventPublication("OrderPlaced", "1.0.0", EventReliability.STANDARD,
                    "brix://schemas/plugin-a/order-placed/1.0.0"))),
            Arguments.of("publishes a BEST_EFFORT event", "ScreenShown", plugin().eventPublication(
                new PluginRuntimeDescriptor.EventPublication("ScreenShown", "1.0.0", EventReliability.BEST_EFFORT,
                    "brix://schemas/plugin-a/screen-shown/1.0.0"))),
            Arguments.of("subscribes to an event", "OrderPaid", plugin().eventSubscription(
                new PluginRuntimeDescriptor.EventSubscription("paid", "OrderPaid", TestRanges.V1, "order-paid.v1",
                    "event-standard", PluginRuntimeDescriptor.EventSubscription.PERSISTENT_INBOX, "event-envelope",
                    "event-standard", "partition-serial", "billing-owner"))),
            Arguments.of("requires a command", "ReserveStock", plugin().consumedCommand(
                new PluginRuntimeDescriptor.ConsumedCommand("ReserveStock", TestRanges.V1, true))),
            Arguments.of("provides a command", "CancelOrder", plugin().providedCommand(
                new PluginRuntimeDescriptor.ProvidedCommand("CancelOrder", "cancel-order.v1", "command-transient-retry",
                    "command-standard", "partition-serial", "command-envelope", "declared-consumers", "command-key",
                    "brix://schemas/plugin-a/cancel-order/1.0.0"))));
    }

    @ParameterizedTest(name = "a plugin that {0}")
    @MethodSource("messages")
    void aHostWithoutARelayDoesNotStartWithARequiredPluginThatDeclaresAMessage(String named, String message,
            PluginRuntimeDescriptor.Builder plugin) {
        PluginRuntimeManager manager = manager(plugin.build(), List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));

        assertEquals("Plugin 'plugin-a' declares the messages [" + message + "], but this host runs no relay, so none "
            + "of them would ever move: set brix.outbox.relay.enabled=true", refused.getMessage());
    }

    @Test
    void itLeavesSuchAnOptionalPluginOutAndSaysWhy() {
        PluginRuntimeDescriptor both = plugin()
            .consumedCommand(new PluginRuntimeDescriptor.ConsumedCommand("ReserveStock", TestRanges.V1, true))
            .consumedCommand(new PluginRuntimeDescriptor.ConsumedCommand("AskForPayment", TestRanges.V1, true)).build();

        PluginRuntimeState state = start(manager(both, List.of())).get(0);

        assertEquals(PluginLifecycleState.STOPPED, state.lifecycleState());
        assertTrue(state.health().message().contains("[AskForPayment, ReserveStock], but this host runs no relay"),
            state.health().message());
    }

    @Test
    void itRunsAPluginThatDeclaresNoneOrOnlyACommandItCanDoWithout() {
        PluginRuntimeDescriptor.Builder optional = plugin().consumedCommand(
            new PluginRuntimeDescriptor.ConsumedCommand("ReserveStock", TestRanges.V1, false));

        for (PluginRuntimeDescriptor descriptor : List.of(plugin().build(), optional.build())) {
            PluginRuntimeState state = start(manager(descriptor, List.of("plugin-a"))).get(0);

            assertEquals(PluginLifecycleState.STARTED, state.lifecycleState());
        }
    }

    private static PluginRuntimeManager manager(PluginRuntimeDescriptor descriptor, List<String> required) {
        BrixPlugin plugin = new QuietPlugin();
        return TestPluginRuntimes.managerWithoutRelay(() -> List.of(plugin), ignored -> Optional.of(descriptor),
            required);
    }

    private static PluginRuntimeDescriptor.Builder plugin() {
        return PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME);
    }

    /** A plugin that binds nothing. */
    private static final class QuietPlugin implements BrixPlugin {

        @Override
        public void configure(PluginBootstrapContext bootstrap) {
        }

        @Override
        public void onStart(PluginContext context) {
        }

        @Override
        public void onStop() {
        }

        @Override
        public BrixHealth health() {
            return BrixHealth.up();
        }
    }
}
