/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import io.runtime.manifest.version.BrixRange;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointDispatchException;
import io.runtime.orchestrator.endpoint.TestEndpointAccessPolicies;
import io.runtime.orchestrator.endpoint.TestEndpointCalls;
import io.runtime.orchestrator.endpoint.TestEndpointHandlers;
import io.runtime.orchestrator.internalcontract.TestInternalContracts;
import io.runtime.orchestrator.operational.OperationalBootstrapContext;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.operational.OperationalModuleIdentity;
import io.runtime.orchestrator.operational.OperationalModuleRuntimeManager;
import io.runtime.orchestrator.operational.PlatformOperationalModule;
import io.runtime.orchestrator.operational.ServiceLoaderOperationalModuleDiscovery;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.plugin.TestPluginRuntimes;
import io.runtime.orchestrator.plugin.TestRanges;
import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.BrixPlugin;
import io.runtime.sdk.plugin.PluginBootstrapContext;
import io.runtime.sdk.plugin.PluginContext;

class HostBootstrapCoordinatorTest {

    @Test
    void publishesOneDeterministicPluginOperationalSnapshotAfterBothManagersStart() {
        Fixture first = fixture();
        Fixture second = fixture();

        RuntimeShellBootstrapHandle firstHandle = first.coordinator.start();
        RuntimeShellBootstrapHandle secondHandle = second.coordinator.start();

        assertTrue(firstHandle.ready());
        assertTrue(secondHandle.ready());
        assertEquals(
            first.dispatcher.routes().stream().map(route ->
                route.method() + " " + route.path() + " " + route.pluginId() + " " + route.endpointId()).toList(),
            second.dispatcher.routes().stream().map(route ->
                route.method() + " " + route.path() + " " + route.pluginId() + " " + route.endpointId()).toList());
        assertEquals(1, first.runtimeView.entryGeneration());
        assertEquals(1, first.dispatcher.routes().size());
    }

    @Test
    void requiredTerminalFailureClosesAdmissionBeforeOneShotFatalCallback() {
        Fixture fixture = fixture();
        List<RuntimeShellBootstrapHandle.FatalReason> fatalActions = new ArrayList<>();
        fixture.coordinator = new HostBootstrapCoordinator(
            fixture.plugins,
            fixture.operational,
            fixture.dispatcher,
            fixture.runtimeView,
            fatalActions::add,
            ModuleMetrics.NOOP);
        RuntimeShellBootstrapHandle handle = fixture.coordinator.start();

        fixture.coordinator.requiredModuleFailed("runtime.required_module_failed", "runtime-test-operational");
        fixture.coordinator.requiredModuleFailed("runtime.required_module_failed", "runtime-test-operational");

        assertFalse(handle.ready());
        assertTrue(fixture.dispatcher.routes().isEmpty());
        assertEquals(1, fatalActions.size());
        assertTrue(handle.fatalFuture().toCompletableFuture().isDone());
    }

    @Test
    void theProcessEndsWhileItsShutdownHooksUseTheHost() throws Exception {
        // System.exit waits for the shutdown hooks, and they stop the modules through the coordinator.
        Fixture fixture = fixture();
        List<Boolean> ready = new ArrayList<>();
        RuntimeShellFatalAction endsTheProcess = reason ->
            ready.add(CompletableFuture.supplyAsync(fixture.coordinator::ready)
                .completeOnTimeout(null, 5, TimeUnit.SECONDS).join());
        fixture.coordinator = new HostBootstrapCoordinator(
            fixture.plugins,
            fixture.operational,
            fixture.dispatcher,
            fixture.runtimeView,
            endsTheProcess,
            ModuleMetrics.NOOP);
        // The owner of an embedded host may end the process where it learns of the failure.
        fixture.coordinator.start().fatalFuture().thenAccept(endsTheProcess::onFatal);

        fixture.coordinator.requiredModuleFailed("runtime.required_module_failed", "runtime-test-operational");

        assertEquals(Collections.nCopies(2, false), ready, "null: the hook waited for the one that ends the process");
    }

    @Test
    void startupFailureCompletesHandleFatalAndKeepsSnapshotUnpublished() {
        Fixture fixture = fixture();
        fixture.operational = new OperationalModuleRuntimeManager(
            List::of,
            List::of,
            TestInternalContracts.binder(new DefaultCapabilityRegistry()),
            fixture.runtimeView,
            List.of("missing-operational"));
        fixture.coordinator = new HostBootstrapCoordinator(
            fixture.plugins,
            fixture.operational,
            fixture.dispatcher,
            fixture.runtimeView,
            ignored -> { },
            ModuleMetrics.NOOP);

        assertThrows(RuntimeException.class, fixture.coordinator::start);

        RuntimeShellBootstrapHandle handle = fixture.coordinator.currentHandle();
        assertNotNull(handle);
        assertFalse(handle.ready());
        assertTrue(handle.readyFuture().toCompletableFuture().isCompletedExceptionally());
        RuntimeShellBootstrapHandle.FatalReason fatal =
            handle.fatalFuture().toCompletableFuture().join();
        assertEquals("runtime.bootstrap_failed", fatal.errorCode());
        assertEquals("host-bootstrap", fatal.moduleId());
        assertTrue(fixture.dispatcher.routes().isEmpty());
        assertFalse(fixture.runtimeView.ready());
    }

    @Test
    void aHostThatWouldServeAnUnapprovedEndpointToAnybodyDoesNotStart() {
        // Root BRX-RS-SECURITY-001, S-1; standard-link plan D300: a descriptor alone opens no endpoint.
        OpenModule module = new OpenModule();
        OperationalModuleDescriptor.EndpointDeclaration open = new OperationalModuleDescriptor.EndpointDeclaration(
            "runtime.status.v1", "GET", "/api/platform/runtime/status", "runtime.status",
            TestEndpointAccessPolicies.anonymous(),
            new EndpointContract("brix://schemas/test-endpoints/no-request/1.0.0",
                "brix://schemas/test-endpoints/thing/1.0.0", 200));
        Fixture fixture = fixture(() -> List.of(new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
            module,
            new OperationalModuleDescriptor(
                new OperationalModuleIdentity("runtime-test-operational", "3.2.0", "runtime-tests"), TestRanges.RUNTIME,
                List.of(), List.of(), Set.of(), Map.of(open.endpointId(), open), Map.of()),
            getClass().getProtectionDomain().getCodeSource().getLocation())));

        EndpointDispatchException refused =
            assertThrows(EndpointDispatchException.class, () -> fixture.coordinator.start());

        assertTrue(refused.getMessage().contains("runtime.status.v1"), refused.getMessage());
        assertTrue(refused.getMessage().contains("not on the platform's list"), refused.getMessage());
        assertFalse(module.started);
        assertTrue(fixture.dispatcher.routes().isEmpty());
    }

    @Test
    void norDoesOneWhosePluginOpensAnEndpoint() {
        OpenPlugin plugin = new OpenPlugin();
        PluginRuntimeDescriptor.EndpointDeclaration open = new PluginRuntimeDescriptor.EndpointDeclaration(
            "plugin-a.status.v1", "GET", "/api/plugin-a/status", "plugin-a.status",
            TestEndpointAccessPolicies.anonymous(),
            new EndpointContract("brix://schemas/test-endpoints/no-request/1.0.0",
                "brix://schemas/test-endpoints/thing/1.0.0", 200));
        Fixture fixture = fixture(new ServiceLoaderOperationalModuleDiscovery()::discover, List.of(plugin),
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME).endpoint(open).build());

        EndpointDispatchException refused =
            assertThrows(EndpointDispatchException.class, () -> fixture.coordinator.start());

        assertTrue(refused.getMessage().contains("plugin-a.status.v1"), refused.getMessage());
        assertTrue(refused.getMessage().contains("not on the platform's list"), refused.getMessage());
        assertFalse(plugin.started);
        assertTrue(fixture.dispatcher.routes().isEmpty());
    }

    @Test
    void theHostReportsWhichModulesItRunsAndWhichItLeftOut() {
        // Root BRX-RS-HOST-008: an optional module that cannot start is left out, with an alarm. D301.
        OpenModule needsAContract = new OpenModule();
        ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule leftOut =
            new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(needsAContract,
                new OperationalModuleDescriptor(
                    new OperationalModuleIdentity("module-b", "3.2.0", "runtime-tests"), TestRanges.RUNTIME, List.of(),
                    List.of(new OperationalModuleDescriptor.RequiredInternalContract("test.contract",
                        Runnable.class.getName(), TestRanges.V1, true, "test.contract")),
                    Set.of("test.contract"), Map.of(), Map.of()),
                getClass().getProtectionDomain().getCodeSource().getLocation());
        OpenPlugin later = new OpenPlugin();
        Fixture fixture = fixture(
            () -> Stream.concat(new ServiceLoaderOperationalModuleDiscovery().discover().stream(), Stream.of(leftOut))
                .toList(),
            List.of(later),
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", BrixRange.parse(">=9.0.0 <10.0.0")).build());

        assertTrue(fixture.coordinator.start().ready());

        assertEquals(Map.of("plugin-a", 0.0, "module-b", 0.0, "runtime-test-operational", 1.0),
            fixture.meters.find(MicrometerModuleMetrics.LOADED).gauges().stream()
                .collect(Collectors.toMap(gauge -> gauge.getId().getTag("module"), Gauge::value)));
        assertFalse(later.started);
        assertFalse(needsAContract.started);
    }

    /** A plugin whose one endpoint the test opens to everybody. */
    private static final class OpenPlugin implements BrixPlugin {

        private boolean started;

        @Override
        public void configure(PluginBootstrapContext bootstrap) {
            bootstrap.bindEndpointHandlerFactory("plugin-a.status",
                context -> TestEndpointHandlers.typed(request -> "ok"));
        }

        @Override
        public void onStart(PluginContext context) {
            started = true;
        }

        @Override
        public void onStop() {
        }

        @Override
        public BrixHealth health() {
            return BrixHealth.up();
        }
    }

    /** A module whose one endpoint the test opens to everybody. */
    private static final class OpenModule implements PlatformOperationalModule {

        private boolean started;

        @Override
        public void configure(OperationalBootstrapContext bootstrap) {
            bootstrap.bindEndpointHandlerFactory("runtime.status",
                context -> TestEndpointHandlers.typed(request -> "ok"));
        }

        @Override
        public void onStart(OperationalContext context) {
            started = true;
        }

        @Override
        public void onStop() {
        }

        @Override
        public BrixHealth health() {
            return BrixHealth.up();
        }
    }

    private Fixture fixture() {
        return fixture(new ServiceLoaderOperationalModuleDiscovery()::discover);
    }

    private Fixture fixture(
            Supplier<List<ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule>> discovery) {
        return fixture(discovery, List.of(), null);
    }

    private Fixture fixture(
            Supplier<List<ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule>> discovery,
            List<BrixPlugin> installed, PluginRuntimeDescriptor descriptor) {
        DefaultPluginEndpointDispatcher dispatcher =
            TestEndpointCalls.dispatcher(Duration.ofSeconds(5));
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        MeterRegistry meters = new SimpleMeterRegistry();
        PluginRuntimeManager plugins = TestPluginRuntimes.manager(
            () -> installed,
            ignored -> Optional.ofNullable(descriptor),
            registry,
            List.of());
        HostRuntimeOperationalView runtimeView =
            new HostRuntimeOperationalView(List.of("runtime-test-operational"));
        OperationalModuleRuntimeManager operational = new OperationalModuleRuntimeManager(
            discovery,
            List::of,
            TestInternalContracts.binder(registry),
            runtimeView,
            List.of("runtime-test-operational"));
        HostBootstrapCoordinator coordinator = new HostBootstrapCoordinator(
            plugins,
            operational,
            dispatcher,
            runtimeView,
            ignored -> { },
            new MicrometerModuleMetrics(() -> meters));
        return new Fixture(dispatcher, plugins, operational, runtimeView, coordinator, meters);
    }

    private static final class Fixture {
        private final DefaultPluginEndpointDispatcher dispatcher;
        private final PluginRuntimeManager plugins;
        private OperationalModuleRuntimeManager operational;
        private final HostRuntimeOperationalView runtimeView;
        private HostBootstrapCoordinator coordinator;
        private final MeterRegistry meters;

        private Fixture(
                DefaultPluginEndpointDispatcher dispatcher,
                PluginRuntimeManager plugins,
                OperationalModuleRuntimeManager operational,
                HostRuntimeOperationalView runtimeView,
                HostBootstrapCoordinator coordinator,
                MeterRegistry meters) {
            this.dispatcher = dispatcher;
            this.plugins = plugins;
            this.operational = operational;
            this.runtimeView = runtimeView;
            this.coordinator = coordinator;
            this.meters = meters;
        }
    }
}
