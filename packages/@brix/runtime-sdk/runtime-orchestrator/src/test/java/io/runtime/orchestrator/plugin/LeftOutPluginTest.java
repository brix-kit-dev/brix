/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import io.runtime.manifest.version.BrixRange;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.command.CommandPolicies;
import io.runtime.orchestrator.command.CommandProviders;
import io.runtime.orchestrator.command.CommandRecord;
import io.runtime.orchestrator.command.CommandStatusReader;
import io.runtime.orchestrator.event.conformance.TestStores;
import io.runtime.orchestrator.invocation.Undeclared;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.query.QueryPolicies;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.command.CommandStatus;
import io.runtime.sdk.event.EventReliability;
import io.runtime.sdk.event.IntegrationEvent;
import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.BrixPlugin;
import io.runtime.sdk.plugin.CommandHandler;
import io.runtime.sdk.plugin.CommandInvocation;
import io.runtime.sdk.plugin.EventHandler;
import io.runtime.sdk.plugin.EventInvocation;
import io.runtime.sdk.plugin.PluginBootstrapContext;
import io.runtime.sdk.plugin.PluginContext;
import io.runtime.sdk.plugin.PluginLifecycleState;
import io.runtime.sdk.query.ContractSchema;

/**
 * An optional plugin that cannot start, for example because it does not support the host's runtime, is left out: the
 * host runs as if the plugin were not installed, and judges the others without it (root BRX-RS-HOST-008, BOOT-012;
 * standard-link plan point 45h-2, D301).
 */
class LeftOutPluginTest {

    /** The runtime versions of a plugin none of these hosts supports. */
    private static final BrixRange LATER = BrixRange.parse(">=9.0.0 <10.0.0");

    private static final String NEEDS_NO_INBOX = PluginRuntimeDescriptor.EventSubscription.NO_DURABLE_IDEMPOTENCY;

    private final Map<BrixPlugin, PluginRuntimeDescriptor> installed = new LinkedHashMap<>();
    private final List<String> stopped = new ArrayList<>();

    @ParameterizedTest(name = "it fails when it starts: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("A plugin that is left out takes no messages, so that the hosts it runs on get them all")
    void aPluginThatIsLeftOutTakesNoMessages(boolean failsWhenItStarts) {
        install(messaging("plugin-a", failsWhenItStarts ? TestRanges.RUNTIME : LATER).build(), failsWhenItStarts);

        PluginRuntimeManager manager = start(List.of());

        assertEquals(PluginLifecycleState.STOPPED, manager.states().get(0).lifecycleState());
        assertEquals(List.of(), manager.eventSubscribers(), "a consumer would hold partitions and deliver nothing");
        assertEquals(List.of(), manager.eventSubscribers("OrderPlaced"));
        assertEquals(List.of(), manager.commandProviders());
        assertEquals(Optional.empty(), manager.commandProvider("ReserveStock"),
            "a sender is told that nobody provides the command");
        assertEquals(Set.of(), manager.eventPublications(), "a name the broker refuses would hold up every consumer");
    }

    @Test
    @DisplayName("The log says which plugin the host runs without, and why")
    void theLogSaysWhichPluginIsMissingAndWhy() {
        install(messaging("plugin-a", LATER).build(), false);
        Logger logger = (Logger) LoggerFactory.getLogger(PluginRuntimeManager.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try {
            start(List.of());
        } finally {
            logger.detachAppender(logged);
        }

        List<String> warnings = logged.list.stream().filter(line -> line.getLevel() == Level.WARN)
            .map(ILoggingEvent::getFormattedMessage).toList();
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).startsWith("event=module.not_loaded module=plugin-a reason=Plugin 'plugin-a' "
            + "supports runtime-sdk-api >=9.0.0 <10.0.0, but this host carries "), warnings.get(0));
    }

    @Test
    @DisplayName("A plugin whose artifact lacks a class is left out like any other that cannot start")
    void aPluginWhoseArtifactLacksAClassIsLeftOut() {
        install(messaging("plugin-a", TestRanges.RUNTIME).build(), LeftOutPluginTest::lackAClass);
        install(PluginRuntimeDescriptor.builder("plugin-b", "1.0.0", TestRanges.RUNTIME).build(), false);

        PluginRuntimeManager manager = start(List.of("plugin-b"));

        assertEquals(List.of(PluginLifecycleState.STOPPED, PluginLifecycleState.STARTED),
            manager.states().stream().map(PluginRuntimeState::lifecycleState).toList());
        assertEquals("java.lang.NoClassDefFoundError: io/acme/Gone", manager.states().get(0).health().message());
        assertEquals(List.of(), manager.eventSubscribers());
        assertEquals(List.of("plugin-a"), stopped, "what it began to start is stopped");
    }

    @Test
    @DisplayName("When the host requires it, the host does not start, and says which plugin lacks which class")
    void aRequiredPluginWhoseArtifactLacksAClassStopsTheHost() {
        install(messaging("plugin-a", TestRanges.RUNTIME).build(), LeftOutPluginTest::lackAClass);

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(List.of("plugin-a")));

        assertEquals("Required plugin 'plugin-a' failed to start: java.lang.NoClassDefFoundError: io/acme/Gone",
            refused.getMessage());
    }

    @Test
    @DisplayName("A checked exception that a plugin throws without declaring it is its own failure too")
    void aPluginThatThrowsACheckedExceptionIsLeftOut() {
        Runnable fails = () -> Undeclared.raise(new IOException("no such file"));
        PluginRuntimeDescriptor descriptor = messaging("plugin-a", TestRanges.RUNTIME).build();
        installed.put(new TestPlugin(descriptor, fails, fails, BrixHealth::up), descriptor);
        install(PluginRuntimeDescriptor.builder("plugin-b", "1.0.0", TestRanges.RUNTIME).build(), false);

        PluginRuntimeManager manager = start(List.of("plugin-b"));

        assertEquals(List.of(PluginLifecycleState.STOPPED, PluginLifecycleState.STARTED),
            manager.states().stream().map(PluginRuntimeState::lifecycleState).toList());
        assertEquals("java.io.IOException: no such file", manager.states().get(0).health().message());
    }

    @Test
    @DisplayName("A plugin that cannot say how it is once it has started is not ready, and the host goes on without it")
    void aPluginWhoseHealthFailsOnceItHasStartedIsNotReady() {
        List<String> asked = new ArrayList<>();
        PluginRuntimeDescriptor descriptor = messaging("plugin-a", TestRanges.RUNTIME).build();
        installed.put(new TestPlugin(descriptor, () -> { }, () -> { }, () -> {
            asked.add("health");
            if (asked.size() > 1) {
                lackAClass();
            }
            return BrixHealth.up();
        }), descriptor);

        PluginRuntimeState state = start(List.of()).states().get(0);

        assertEquals(PluginLifecycleState.STARTED, state.lifecycleState());
        assertFalse(state.ready());
        assertEquals("java.lang.NoClassDefFoundError: io/acme/Gone", state.health().message());
        asked.clear();
        assertEquals("Required Runtime Shell modules did not reach readiness; not ready: "
            + "plugin-a (java.lang.NoClassDefFoundError: io/acme/Gone)",
            assertThrows(IllegalStateException.class, () -> start(List.of("plugin-a"))).getMessage());
    }

    @Test
    @DisplayName("Running out of memory is the host's failure, whichever plugin was starting")
    void runningOutOfMemoryIsNoFailureOfThePlugin() {
        install(messaging("plugin-a", TestRanges.RUNTIME).build(), () -> {
            throw new OutOfMemoryError("as a test");
        });

        assertThrows(OutOfMemoryError.class, () -> start(List.of()));
    }

    @Test
    @DisplayName("Events of a plugin that is left out, from earlier or from another host, are still delivered")
    void aPluginThatIsLeftOutStaysThePublisherOfItsEvents() {
        install(messaging("plugin-a", LATER).build(), false);

        assertEquals(Optional.of("plugin-a"), start(List.of()).eventPublisher("OrderPlaced"));
    }

    @Test
    @DisplayName("What became of the commands of a plugin that is left out is still read from its records")
    void theStatusOfItsCommandsIsStillKnown() {
        install(messaging("plugin-a", LATER).build(), false);
        CommandStatusReader statuses =
            new CommandStatusReader(CommandProviders.of(start(List.of())), RecordsOfPluginA::new, () -> null);

        assertEquals(CommandStatus.State.SUCCEEDED,
            statuses.status("plugin-y", "ReserveStock", 42L, "c-1", id -> Optional.empty()).state());
    }

    @Test
    @DisplayName("Of two plugins with the same event and command, the one that runs publishes and provides them")
    void ofTwoPluginsWithTheSameMessagesTheOneThatRunsCounts() {
        install(messaging("plugin-b", LATER).build(), false);
        install(messaging("plugin-a", TestRanges.RUNTIME).build(), false);

        PluginRuntimeManager manager = start(List.of("plugin-a"));

        assertEquals(Optional.of("plugin-a"), manager.eventPublisher("OrderPlaced"));
        assertEquals("plugin-a", manager.commandProvider("ReserveStock").orElseThrow().pluginId());
    }

    @Test
    @DisplayName("A subscription that keeps no inbox is judged by the publisher that runs")
    void aSubscriptionWithoutAnInboxIsJudgedByThePublisherThatRuns() {
        install(subscriber("plugin-s", NEEDS_NO_INBOX).build(), false);
        install(PluginRuntimeDescriptor.builder("plugin-b", "1.0.0", LATER)
            .eventPublication(orderPlaced("plugin-b", EventReliability.BEST_EFFORT)).build(), false);
        install(PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
            .requiredCapabilities(List.of(EventBusCapability.class.getName()))
            .data("plugin_a", "plugin_a_outbox", "")
            .eventPublication(orderPlaced("plugin-a", EventReliability.CRITICAL)).build(), false);

        PluginRuntimeException refused =
            assertThrows(PluginRuntimeException.class, () -> start(List.of("plugin-s", "plugin-a")));

        assertTrue(refused.getMessage().contains("keeps no inbox, but OrderPlaced is CRITICAL"), refused.getMessage());
    }

    @ParameterizedTest(name = "it fails when it starts: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("Whoever needs a plugin that is left out is left out too")
    void whoNeedsAPluginThatIsLeftOutIsLeftOutToo(boolean failsWhenItStarts) {
        installTheChain(failsWhenItStarts);

        PluginRuntimeManager manager = start(List.of());

        assertEquals(List.of(PluginLifecycleState.STOPPED, PluginLifecycleState.STOPPED),
            manager.states().stream().map(PluginRuntimeState::lifecycleState).toList());
        manager.stop();
        assertEquals(failsWhenItStarts ? List.of("plugin-a", "plugin-y") : List.of(), stopped,
            "each that had begun to start is stopped once, and not again with its host");
    }

    @ParameterizedTest(name = "it fails when it starts: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("A required plugin that needs one that is left out stops the host")
    void aRequiredPluginThatNeedsOneThatIsLeftOutStopsTheHost(boolean failsWhenItStarts) {
        installTheChain(failsWhenItStarts);

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(List.of("plugin-y")));

        assertEquals("Plugin 'plugin-y' requires command ReserveStock, which no plugin on this host provides",
            refused.getMessage());
    }

    @Test
    @DisplayName("A plugin that stops with its host is not left out: what arrives meanwhile waits for the next start")
    void aPluginThatStopsWithItsHostIsNotLeftOut() {
        install(messaging("plugin-a", TestRanges.RUNTIME).build(), false);
        PluginRuntimeManager manager = start(List.of("plugin-a"));
        assertFalse(manager.eventSubscribers("OrderPlaced").isEmpty());

        manager.stop();

        assertNull(manager.eventSubscribers("OrderPlaced").get(0).handler());
        assertNull(manager.commandProvider("ReserveStock").orElseThrow().handler());
    }

    /**
     * Y needs the command of A. A fails when it starts, after Y has started, or it needs a query nobody provides, which
     * is checked after the commands.
     */
    private void installTheChain(boolean failsWhenItStarts) {
        install(PluginRuntimeDescriptor.builder("plugin-y", "1.0.0", TestRanges.RUNTIME)
            .data("plugin_y", "plugin_y_outbox", "")
            .consumedCommand(new PluginRuntimeDescriptor.ConsumedCommand("ReserveStock", TestRanges.V1, true))
            .build(), false);
        PluginRuntimeDescriptor.Builder provider = messaging("plugin-a", TestRanges.RUNTIME);
        if (!failsWhenItStarts) {
            provider.consumedQuery(new PluginRuntimeDescriptor.ConsumedQuery("plugin-q.price", TestRanges.V1, true,
                QueryPolicies.TIMEOUT_INTERACTIVE, QueryPolicies.RETRY_NONE));
        }
        install(provider.build(), failsWhenItStarts);
    }

    /** A plugin that publishes an event, subscribes to it and provides a command. */
    private static PluginRuntimeDescriptor.Builder messaging(String pluginId, BrixRange runtime) {
        return subscriber(pluginId, NEEDS_NO_INBOX, runtime)
            .data(pluginId.replace('-', '_'), "", pluginId.replace('-', '_') + "_inbox")
            .eventPublication(orderPlaced(pluginId, EventReliability.BEST_EFFORT))
            .providedCommand(new PluginRuntimeDescriptor.ProvidedCommand("ReserveStock", "reserve-stock.v1",
                "command-transient-retry", "command-standard", "partition-serial", "command-envelope",
                "declared-consumers", "command-key", "brix://schemas/plugin-a/reserve-stock/1.0.0"));
    }

    private static PluginRuntimeDescriptor.Builder subscriber(String pluginId, String idempotency) {
        return subscriber(pluginId, idempotency, TestRanges.RUNTIME);
    }

    private static PluginRuntimeDescriptor.Builder subscriber(String pluginId, String idempotency, BrixRange runtime) {
        String publisher = pluginId.equals("plugin-s") ? "plugin-a" : pluginId;
        return PluginRuntimeDescriptor.builder(pluginId, "1.0.0", runtime)
            .eventSubscription(new PluginRuntimeDescriptor.EventSubscription("orders", "OrderPlaced", TestRanges.V1,
                "order-placed.v1", "event-standard", idempotency, "event-envelope", "event-standard",
                "partition-serial", publisher + "-owner"));
    }

    private static PluginRuntimeDescriptor.EventPublication orderPlaced(String pluginId, EventReliability reliability) {
        return new PluginRuntimeDescriptor.EventPublication("OrderPlaced", "1.0.0", reliability,
            "brix://schemas/" + pluginId + "/order-placed/1.0.0");
    }

    private void install(PluginRuntimeDescriptor descriptor, boolean failsWhenItStarts) {
        install(descriptor, () -> {
            if (failsWhenItStarts) {
                throw new IllegalStateException("it does not start");
            }
        });
    }

    private void install(PluginRuntimeDescriptor descriptor, Runnable whenStarted) {
        String pluginId = descriptor.identity().pluginId();
        installed.put(new TestPlugin(descriptor, whenStarted, () -> stopped.add(pluginId), BrixHealth::up), descriptor);
    }

    /** What the class loader throws where a plugin's code first uses a class its artifact lacks. */
    private static void lackAClass() {
        throw new NoClassDefFoundError("io/acme/Gone");
    }

    private PluginRuntimeManager start(List<String> required) {
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> List.copyOf(installed.keySet()),
            plugin -> Optional.of(installed.get(plugin)),
            new DefaultCapabilityRegistry(),
            required,
            List::of,
            null,
            new OwnersWithABus());
        TestPluginRuntimes.start(manager);
        return manager;
    }

    /** Binds a handler for each message its manifest declares. */
    private record TestPlugin(PluginRuntimeDescriptor descriptor, Runnable whenStarted, Runnable whenStopped,
            Supplier<BrixHealth> howItIs) implements BrixPlugin {

        @Override
        public void configure(PluginBootstrapContext bootstrap) {
            descriptor.eventSubscriptions().keySet().forEach(handlerId ->
                bootstrap.bindEventHandlerFactory(handlerId, context -> new OrderPlacedHandler()));
            descriptor.providedCommands().values().forEach(command ->
                bootstrap.bindCommandHandlerFactory(command.handlerId(), context -> new ReserveStockHandler()));
        }

        @Override
        public void onStart(PluginContext context) {
            whenStarted.run();
        }

        @Override
        public void onStop() {
            whenStopped.run();
        }

        @Override
        public BrixHealth health() {
            return howItIs.get();
        }
    }

    /** Another host ran plugin-a, which carried out the command. */
    private static final class RecordsOfPluginA implements TestStores.Commands {

        @Override
        public Optional<CommandRecord> find(String ownerId, String handlerId, String commandId) {
            assertEquals("plugin-a", ownerId);
            assertEquals("reserve-stock.v1", handlerId);
            return Optional.of(new CommandRecord(commandId, CommandStatus.State.SUCCEEDED,
                CommandPolicies.ownerScope("plugin-y", 42L, "ReserveStock"), "o-7", 42L, null, null,
                OffsetDateTime.parse("2026-12-20T03:00:00Z")));
        }
    }

    /** Gives every plugin an event bus, as the host's persistence adapter does. */
    private static final class OwnersWithABus implements OwnerPersistenceProvider, EventBusCapability {

        @Override
        public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
            return Optional.empty();
        }

        @Override
        public Optional<EventBusCapability> eventBusFor(String ownerModuleId) {
            return Optional.of(this);
        }

        @Override
        public void publishIntegration(IntegrationEvent event) {
        }
    }

    private static final class OrderPlacedHandler implements EventHandler<OrderPlacedHandler.OrderPlaced> {

        record OrderPlaced(String orderId) {
        }

        @Override
        public CompletionStage<Void> handle(EventInvocation<OrderPlaced> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    private static final class ReserveStockHandler implements CommandHandler<ReserveStockHandler.ReserveStock> {

        @ContractSchema("brix://schemas/plugin-a/reserve-stock/1.0.0")
        record ReserveStock(String sku) {
        }

        @Override
        public CompletionStage<Void> handle(CommandInvocation<ReserveStock> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
