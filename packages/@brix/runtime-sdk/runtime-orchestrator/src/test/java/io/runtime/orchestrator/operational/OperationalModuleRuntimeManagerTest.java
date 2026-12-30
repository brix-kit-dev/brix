/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.operational;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import tools.jackson.databind.JsonNode;

import io.runtime.manifest.version.ArtifactVersion;
import io.runtime.manifest.version.BrixRange;
import io.runtime.orchestrator.bootstrap.HostRuntimeOperationalView;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointPolicies;
import io.runtime.orchestrator.endpoint.TestEndpointAccessPolicies;
import io.runtime.orchestrator.internalcontract.InternalContractBinder;
import io.runtime.orchestrator.internalcontract.TestInternalContracts;
import io.runtime.orchestrator.invocation.Undeclared;
import io.runtime.orchestrator.persistence.RecordingPersistence;
import io.runtime.orchestrator.plugin.TestPluginRuntimes;
import io.runtime.orchestrator.plugin.TestRanges;
import io.runtime.sdk.internalcontract.InternalContractProvider;
import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.ManagedTask;
import io.runtime.sdk.plugin.PluginLifecycleState;
import io.runtime.sdk.plugin.TaskInvocation;

class OperationalModuleRuntimeManagerTest {

    @Test
    void requiredModuleRemainsUnpublishedUntilO8() {
        OperationalModuleRuntimeManager manager = manager(
            new ServiceLoaderOperationalModuleDiscovery()::discover,
            List.of("runtime-test-operational"));

        var prepared = manager.prepare();

        assertEquals(PluginLifecycleState.RESOLVED, prepared.get(0).lifecycleState());
        assertFalse(prepared.get(0).entriesPublished());
        assertFalse(manager.ready());
        assertEquals(1, manager.preparedRouteDeclarations().size());
        assertTrue(manager.preparedRoutes().isEmpty());

        manager.startPrepared();

        assertEquals(PluginLifecycleState.STARTED, manager.states().get(0).lifecycleState());
        assertEquals(1, manager.preparedRoutes().size());

        manager.markPublished();

        assertTrue(manager.ready());
        assertTrue(manager.states().get(0).entriesPublished());
    }

    @Test
    void missingRequiredOperationalProviderFailsFast() {
        OperationalModuleRuntimeManager manager = manager(List::of, List.of("required-operational"));

        OperationalRuntimeException failure =
            assertThrows(OperationalRuntimeException.class, manager::prepare);

        assertEquals("operational.required_provider_missing", failure.diagnosticCode());
        assertFalse(manager.ready());
    }

    @ParameterizedTest(name = "required: {0}")
    @ValueSource(booleans = {true, false})
    void aModuleThatDoesNotSupportTheHostsRuntimeStopsTheHost(boolean required) {
        // Root BRX-RS-HOST-017; standard-link plan D301: the runtime it carries says which version the host runs.
        OperationalModuleDescriptor later = new OperationalModuleDescriptor(
            new OperationalModuleIdentity("later-module", "9.0.0", "runtime-tests"),
            BrixRange.parse(">=9.0.0 <10.0.0"), List.of(), List.of(), java.util.Set.of(), java.util.Map.of(),
            java.util.Map.of());
        OperationalModuleRuntimeManager manager = manager(() -> List.of(
            new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
                operationalModuleWithoutBindings(), later,
                getClass().getProtectionDomain().getCodeSource().getLocation())),
            required ? List.of("later-module") : List.of());

        OperationalRuntimeException refused = assertThrows(OperationalRuntimeException.class, manager::prepare);

        assertEquals("operational.runtime.version_mismatch", refused.diagnosticCode());
        assertEquals("Operational module 'later-module' supports runtime-orchestrator >=9.0.0 <10.0.0, but this host "
            + "carries " + ArtifactVersion.read("runtime-orchestrator", getClass().getClassLoader()),
            refused.getMessage());
    }

    @Test
    void anOptionalModuleThatCannotStartIsLeftOutAndItsStateSaysWhy() {
        // Root BRX-RS-HOST-008: for example, the plugin that provides the contract it needs was left out.
        OperationalModuleDescriptor.EndpointDeclaration endpoint =
            descriptor("needs-a-contract").endpoints().values().iterator().next();
        OperationalModuleDescriptor needsAContract = new OperationalModuleDescriptor(
            new OperationalModuleIdentity("needs-a-contract", "3.2.0", "runtime-tests"), TestRanges.RUNTIME, List.of(),
            List.of(new OperationalModuleDescriptor.RequiredInternalContract("test.contract", Runnable.class.getName(),
                TestRanges.V1, true, "test.contract")),
            java.util.Set.of("test.contract"), java.util.Map.of(endpoint.endpointId(), endpoint), java.util.Map.of());
        AtomicBoolean started = new AtomicBoolean();
        PlatformOperationalModule provider = new PlatformOperationalModule() {
            @Override
            public void configure(OperationalBootstrapContext bootstrap) {
                bootstrap.bindEndpointHandlerFactory("runtime.status", context -> typed());
            }

            @Override
            public void onStart(OperationalContext context) {
                started.set(true);
            }

            @Override
            public void onStop() {
            }

            @Override
            public io.runtime.sdk.plugin.BrixHealth health() {
                return io.runtime.sdk.plugin.BrixHealth.up();
            }
        };
        OperationalModuleRuntimeManager manager = manager(() -> List.of(
            new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(provider, needsAContract,
                getClass().getProtectionDomain().getCodeSource().getLocation())), List.of());

        manager.prepare();

        OperationalModuleRuntimeState state = manager.states().get(0);
        assertEquals("needs-a-contract", state.identity().moduleId());
        assertEquals(PluginLifecycleState.STOPPED, state.lifecycleState());
        assertEquals("internal_contract.provider_missing", state.diagnosticCode());
        assertEquals(List.of(), manager.preparedRouteDeclarations(), "its paths are free for others");

        manager.startPrepared();
        manager.markPublished();

        assertFalse(started.get());
        assertEquals(PluginLifecycleState.STOPPED, manager.states().get(0).lifecycleState());
        assertEquals(List.of(), manager.preparedRoutes());
        assertTrue(manager.ready());
    }

    @Test
    void aModuleWhoseArtifactLacksAClassIsLeftOutAndARequiredOneStopsTheHost() {
        // Review of 2026-12-25, finding 9: such an Error passed every handler of the host's start.
        assertLeftOut(new NoClassDefFoundError("io/acme/Gone"));
    }

    @Test
    void aModuleThatThrowsACheckedExceptionIsLeftOutAndARequiredOneStopsTheHost() {
        assertLeftOut(new IOException("no such file"));
    }

    private void assertLeftOut(Throwable failure) {
        var fails = module(() -> Undeclared.raise(failure), BrixHealth::up);
        OperationalModuleRuntimeManager without = manager(() -> List.of(fails), List.of());

        without.prepare();
        without.startPrepared();
        without.markPublished();

        assertEquals(PluginLifecycleState.STOPPED, without.states().get(0).lifecycleState());
        assertTrue(without.ready());
        OperationalRuntimeException refused = assertThrows(OperationalRuntimeException.class,
            () -> manager(() -> List.of(fails), List.of("test-module")).prepare());
        assertEquals("Required operational module 'test-module' failed to start: " + failure, refused.getMessage());
    }

    @Test
    void aModuleWhoseHealthFailsOnceItHasStartedIsNotReady() {
        List<String> asked = new ArrayList<>();
        var module = module(() -> { }, () -> {
            asked.add("health");
            if (asked.size() > 1) {
                throw new NoClassDefFoundError("io/acme/Gone");
            }
            return BrixHealth.up();
        });
        OperationalModuleRuntimeManager manager = manager(() -> List.of(module), List.of("test-module"));

        manager.prepare();
        manager.startPrepared();
        manager.markPublished();

        assertEquals(PluginLifecycleState.STARTED, manager.states().get(0).lifecycleState());
        assertFalse(manager.ready());
        assertEquals("java.lang.NoClassDefFoundError: io/acme/Gone", manager.states().get(0).health().message());
    }

    private ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule module(Runnable whenConfigured,
            Supplier<BrixHealth> howItIs) {
        return new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
            new PlatformOperationalModule() {
                @Override
                public void configure(OperationalBootstrapContext bootstrap) {
                    whenConfigured.run();
                    bootstrap.bindEndpointHandlerFactory("runtime.status", context -> new AnswersOk());
                }

                @Override
                public void onStart(OperationalContext context) {
                }

                @Override
                public void onStop() {
                }

                @Override
                public BrixHealth health() {
                    return howItIs.get();
                }
            }, descriptor("test-module"), getClass().getProtectionDomain().getCodeSource().getLocation());
    }

    @Test
    void missingDescriptorFactoryFailsBidirectionalValidation() {
        PlatformOperationalModule provider = new PlatformOperationalModule() {
            @Override
            public void configure(OperationalBootstrapContext bootstrap) {
            }

            @Override
            public void onStart(OperationalContext context) {
            }

            @Override
            public void onStop() {
            }

            @Override
            public io.runtime.sdk.plugin.BrixHealth health() {
                return io.runtime.sdk.plugin.BrixHealth.up();
            }
        };
        OperationalModuleDescriptor descriptor = descriptor("factory-test");
        var discovered = new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
            provider,
            descriptor,
            provider.getClass().getProtectionDomain().getCodeSource().getLocation());
        OperationalModuleRuntimeManager manager = manager(
            () -> List.of(discovered),
            List.of("factory-test"));

        OperationalRuntimeException failure =
            assertThrows(OperationalRuntimeException.class, manager::prepare);

        assertEquals("operational.factory.binding_mismatch", failure.diagnosticCode());
        assertEquals(PluginLifecycleState.STOPPED, manager.states().get(0).lifecycleState());
    }

    @Test
    void endpointFactoryIsNotInvokedBeforeHostB2() {
        AtomicBoolean factoryInvoked = new AtomicBoolean();
        PlatformOperationalModule provider = new PlatformOperationalModule() {
            @Override
            public void configure(OperationalBootstrapContext bootstrap) {
                bootstrap.bindEndpointHandlerFactory("runtime.status", context -> {
                    factoryInvoked.set(true);
                    return typed();
                });
            }

            @Override
            public void onStart(OperationalContext context) {
            }

            @Override
            public void onStop() {
            }

            @Override
            public io.runtime.sdk.plugin.BrixHealth health() {
                return io.runtime.sdk.plugin.BrixHealth.up();
            }
        };
        var discovered = new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
            provider,
            descriptor("barrier-test"),
            provider.getClass().getProtectionDomain().getCodeSource().getLocation());
        OperationalModuleRuntimeManager manager = manager(
            () -> List.of(discovered),
            List.of("barrier-test"));

        manager.prepare();
        assertFalse(factoryInvoked.get());

        manager.startPrepared();
        assertTrue(factoryInvoked.get());
    }

    @Test
    void aTypedHandlerStartsWithItsSchemasAndPublishesItsContract() {
        // Root BRX-RS-HOST-014; idempotency design D78: the dispatcher checks requests and responses against them.
        EndpointContract contract = new EndpointContract("brix://schemas/test-endpoints/create-thing-request/1.0.0",
            "brix://schemas/test-endpoints/thing/1.0.0", 201);
        OperationalModuleRuntimeManager manager = moduleWith(contract, typed());

        manager.prepare();
        manager.startPrepared();

        assertEquals(contract, manager.preparedRoutes().get(0).contract());
    }

    @Test
    void aTypedHandlerDoesNotStartWithoutItsRequestSchema() {
        OperationalRuntimeException failure = startFails(new EndpointContract(
            "brix://schemas/test-endpoints/no-such-request/1.0.0", "brix://schemas/test-endpoints/thing/1.0.0", 201));

        assertEquals("operational.endpoint.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("endpoint 'runtime.status.v1' "), failure.getMessage());
        assertTrue(failure.getMessage().contains(
            "request schema 'brix://schemas/test-endpoints/no-such-request/1.0.0'"), failure.getMessage());
    }

    @Test
    void aTypedHandlerDoesNotStartWithoutItsResponseSchema() {
        OperationalRuntimeException failure = startFails(new EndpointContract(
            "brix://schemas/test-endpoints/create-thing-request/1.0.0", "brix://schemas/test-endpoints/no-such-answer/1.0.0",
            201));

        assertTrue(failure.getMessage().contains("response schema"), failure.getMessage());
    }

    @Test
    void anEndpointThatAnswersNoBodyDoesNotStartWithoutItsResponseSchema() {
        // Root BRX-RS-MANIFEST-017, MANIFEST-018; convergence list point 45k-2a: an answer without a body still names
        // its schema, and the schema is there. That it names one, the contract sees to (point 45k-2b-1).
        OperationalRuntimeException absent = startFails(new EndpointContract(
            "brix://schemas/test-endpoints/create-thing-request/1.0.0",
            "brix://schemas/test-endpoints/no-such-answer/1.0.0", 204));

        assertEquals("operational.endpoint.invalid", absent.diagnosticCode());
        assertTrue(absent.getMessage().contains("endpoint 'runtime.status.v1' names the response schema "
            + "'brix://schemas/test-endpoints/no-such-answer/1.0.0', which is not on its class path"),
            absent.getMessage());
    }

    @Test
    void anEndpointThatAnswersNoBodyStartsWithItsResponseSchema() {
        EndpointContract contract = new EndpointContract("brix://schemas/test-endpoints/create-thing-request/1.0.0",
            "brix://schemas/test-endpoints/no-content/1.0.0", 204);
        OperationalModuleRuntimeManager manager = moduleWith(contract, typed());

        manager.prepare();
        manager.startPrepared();

        assertEquals(204, manager.preparedRoutes().get(0).contract().status());
    }

    @Test
    void anEndpointThatReplaysItsResultsWritesToTheOwnerOfItsContract() {
        // Idempotency design D79: the record goes to the table of the owner that declares the writes.
        OperationalModuleRuntimeManager manager = replayingModule(Set.of("run"), typed());

        manager.prepare();
        manager.startPrepared();

        EndpointContract.Replay replay = manager.preparedRoutes().get(0).contract().replay();
        assertEquals("test.write", replay.writeContract());
        assertEquals("owner-plugin", replay.writeOwner());
    }

    @Test
    void anEndpointCannotReplayThroughAContractThatKeepsNoResults() {
        OperationalModuleRuntimeManager manager = replayingModule(Set.of(), typed());

        manager.prepare();
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class, manager::startPrepared);

        assertEquals("operational.endpoint.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("declares no replayableWrites"), failure.getMessage());
    }

    private static EndpointHandler<JsonNode, Object> typed() {
        return new AnswersOk();
    }

    /** A handler whose class names its request type: the runtime starts no lambda (convergence list point 45k-2b-3). */
    private static final class AnswersOk implements EndpointHandler<JsonNode, Object> {
        @Override
        public CompletionStage<Object> handle(EndpointInvocation<JsonNode> invocation) {
            return CompletableFuture.completedFuture("ok");
        }
    }

    /** A module whose endpoint writes through a contract of a plugin, which declares {@code replayableWrites}. */
    private OperationalModuleRuntimeManager replayingModule(Set<String> replayableWrites,
            EndpointHandler<?, ?> handler) {
        var endpoint = new OperationalModuleDescriptor.EndpointDeclaration(
            "runtime.status.v1",
            "POST",
            "/api/platform/runtime/status",
            "runtime.status",
            TestEndpointAccessPolicies.platform("platform:runtime:read"),
            new EndpointContract("brix://schemas/test-endpoints/create-thing-request/1.0.0",
                "brix://schemas/test-endpoints/thing/1.0.0", 201, EndpointPolicies.TIMEOUT_DEFAULT,
                new EndpointContract.Replay("runtime.status", Duration.ofHours(24), "test.write", null)));
        var descriptor = new OperationalModuleDescriptor(
            new OperationalModuleIdentity("replaying-test", "3.2.0", "runtime-tests"),
            TestRanges.RUNTIME,
            List.of(),
            List.of(new OperationalModuleDescriptor.RequiredInternalContract(
                "test.write", Runnable.class.getName(), TestRanges.V1, true, "test.write")),
            Set.of("test.write"),
            java.util.Map.of(endpoint.endpointId(), endpoint),
            java.util.Map.of());
        PlatformOperationalModule provider = new PlatformOperationalModule() {
            @Override
            public void configure(OperationalBootstrapContext bootstrap) {
                bootstrap.bindEndpointHandlerFactory("runtime.status", context -> handler);
            }

            @Override
            public void onStart(OperationalContext context) {
            }

            @Override
            public void onStop() {
            }

            @Override
            public io.runtime.sdk.plugin.BrixHealth health() {
                return io.runtime.sdk.plugin.BrixHealth.up();
            }
        };
        var discovered = new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
            provider,
            descriptor,
            provider.getClass().getProtectionDomain().getCodeSource().getLocation());
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        InternalContractBinder contracts = TestInternalContracts.binder(registry,
            owner -> "owner-plugin".equals(owner)
                ? java.util.Optional.of(new RecordingPersistence())
                : java.util.Optional.empty());
        contracts.bindPlugin(
            io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.builder("owner-plugin", "3.2.0", TestRanges.RUNTIME)
                .providedInternalContract(new io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.ProvidedInternalContract(
                    "test.write", Runnable.class.getName(), "1.0.0", "test.provider", "owner-plugin", replayableWrites))
                .build(),
            bootstrap -> bootstrap.bind("test.write", Runnable.class, context -> () -> { }),
            Set.of());
        return new OperationalModuleRuntimeManager(
            () -> List.of(discovered),
            List::of,
            contracts,
            TestPluginRuntimes.view(List.of("replaying-test")),
            List.of("replaying-test"));
    }

    private OperationalRuntimeException startFails(EndpointContract contract) {
        OperationalModuleRuntimeManager manager = moduleWith(contract, typed());
        manager.prepare();
        return assertThrows(OperationalRuntimeException.class, manager::startPrepared);
    }

    private OperationalModuleRuntimeManager moduleWith(EndpointContract contract, EndpointHandler<?, ?> handler) {
        var endpoint = new OperationalModuleDescriptor.EndpointDeclaration(
            "runtime.status.v1",
            "POST",
            "/api/platform/runtime/status",
            "runtime.status",
            TestEndpointAccessPolicies.platform("platform:runtime:read"),
            contract);
        var descriptor = new OperationalModuleDescriptor(
            new OperationalModuleIdentity("typed-test", "3.2.0", "runtime-tests"),
            TestRanges.RUNTIME,
            List.of(),
            List.of(),
            java.util.Set.of(),
            java.util.Map.of(endpoint.endpointId(), endpoint),
            java.util.Map.of());
        PlatformOperationalModule provider = new PlatformOperationalModule() {
            @Override
            public void configure(OperationalBootstrapContext bootstrap) {
                bootstrap.bindEndpointHandlerFactory("runtime.status", context -> handler);
            }

            @Override
            public void onStart(OperationalContext context) {
            }

            @Override
            public void onStop() {
            }

            @Override
            public io.runtime.sdk.plugin.BrixHealth health() {
                return io.runtime.sdk.plugin.BrixHealth.up();
            }
        };
        var discovered = new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
            provider,
            descriptor,
            provider.getClass().getProtectionDomain().getCodeSource().getLocation());
        return manager(() -> List.of(discovered), List.of("typed-test"));
    }

    @Test
    void onlyAModuleThatListsThePrivilegeGetsTheViewOfTheMessages() {
        // Root BRX-RS-HOST-025 item 1: a privilege that platform-operational.yaml does not name is refused.
        RuntimeMessageView messages = mock(RuntimeMessageView.class);
        List<RuntimeMessageView> given = new ArrayList<>();

        startLookingAtTheMessages(Set.of("runtime.message-view"), messages, given);
        assertEquals(List.of(messages), given);

        for (Set<String> others : List.of(Set.<String>of(),
                Set.of("runtime.message-views", "RUNTIME.MESSAGE-VIEW", "*"))) {
            assertEquals("runtime_view.privilege_denied", assertThrows(OperationalRuntimeException.class,
                () -> startLookingAtTheMessages(others, messages, given)).diagnosticCode());
        }
        assertEquals(1, given.size(), "a module that is refused gets nothing, and does not start");
    }

    /** Starts a module that takes the view of the messages when its endpoint's handler is created. */
    private static void startLookingAtTheMessages(Set<String> privileges, RuntimeMessageView messages,
            List<RuntimeMessageView> given) {
        var endpoint = new OperationalModuleDescriptor.EndpointDeclaration("runtime.status.v1", "GET",
            "/api/platform/runtime/status", "runtime.status", TestEndpointAccessPolicies.platform("platform:runtime:read"),
            new EndpointContract("brix://schemas/test-endpoints/no-request/1.0.0",
                "brix://schemas/test-endpoints/thing/1.0.0", 200));
        var descriptor = new OperationalModuleDescriptor(
            new OperationalModuleIdentity("looking-test", "3.2.0", "runtime-tests"), TestRanges.RUNTIME, List.of(),
            List.of(), privileges, Map.of(endpoint.endpointId(), endpoint), Map.of());
        PlatformOperationalModule module = new PlatformOperationalModule() {
            @Override
            public void configure(OperationalBootstrapContext bootstrap) {
                bootstrap.bindEndpointHandlerFactory("runtime.status", context -> {
                    given.add(context.runtimeView().messages());
                    return new CloseableEndpoint(new ArrayList<>(), "endpoint");
                });
            }

            @Override
            public void onStart(OperationalContext context) {
            }

            @Override
            public void onStop() {
            }

            @Override
            public io.runtime.sdk.plugin.BrixHealth health() {
                return io.runtime.sdk.plugin.BrixHealth.up();
            }
        };
        var discovered = new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(module, descriptor,
            module.getClass().getProtectionDomain().getCodeSource().getLocation());
        OperationalModuleRuntimeManager manager = new OperationalModuleRuntimeManager(() -> List.of(discovered),
            List::of, TestInternalContracts.binder(new DefaultCapabilityRegistry()),
            new HostRuntimeOperationalView(List.of("looking-test"), messages), List.of("looking-test"));
        manager.prepare();
        manager.startPrepared();
    }

    @Test
    void aViewThatDoesNotSpeakOfMessagesGivesThemToNobody() {
        RuntimeOperationalView silent = new RuntimeOperationalView() {
            @Override
            public long entryGeneration() {
                return 1;
            }

            @Override
            public boolean ready() {
                return true;
            }

            @Override
            public Set<String> requiredModuleIds() {
                return Set.of();
            }
        };

        assertEquals("runtime_view.privilege_denied",
            assertThrows(OperationalRuntimeException.class, silent::messages).diagnosticCode());
    }

    @Test
    void startupFailureReleasesCreatedOperationalResourcesInReverseOrder() {
        List<String> closeOrder = new java.util.ArrayList<>();
        PlatformOperationalModule provider = new PlatformOperationalModule() {
            @Override
            public void configure(OperationalBootstrapContext bootstrap) {
                bootstrap.bindEndpointHandlerFactory(
                    "runtime.status",
                    context -> new CloseableEndpoint(closeOrder, "endpoint"));
                bootstrap.bindTaskFactory(
                    "runtime.task",
                    context -> new CloseableTask(closeOrder, "task"));
            }

            @Override
            public void onStart(OperationalContext context) {
                throw new OperationalRuntimeException(
                    "operational.start.injected_failure",
                    "Injected startup failure");
            }

            @Override
            public void onStop() {
            }

            @Override
            public io.runtime.sdk.plugin.BrixHealth health() {
                return io.runtime.sdk.plugin.BrixHealth.up();
            }
        };
        var discovered = new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
            provider,
            descriptorWithTask("resource-cleanup-test"),
            provider.getClass().getProtectionDomain().getCodeSource().getLocation());
        OperationalModuleRuntimeManager manager = manager(
            () -> List.of(discovered),
            List.of("resource-cleanup-test"));

        manager.prepare();
        OperationalRuntimeException failure =
            assertThrows(OperationalRuntimeException.class, manager::startPrepared);

        assertEquals("operational.start.injected_failure", failure.diagnosticCode());
        assertEquals(PluginLifecycleState.STOPPED, manager.states().get(0).lifecycleState());
        assertFalse(manager.states().get(0).entriesPublished());
        assertTrue(manager.preparedRoutes().isEmpty());
        assertEquals(List.of("task", "endpoint"), closeOrder);
    }

    @Test
    void duplicateSameArtifactInternalContractProvidersFailFast() {
        PlatformOperationalModule module = operationalModuleWithoutBindings();
        var discovered = new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
            module,
            providerDescriptor("provider-duplicate"),
            module.getClass().getProtectionDomain().getCodeSource().getLocation());
        InternalContractProvider first =
            bootstrap -> bootstrap.bind("test.contract", Runnable.class, context -> () -> { });
        InternalContractProvider second =
            bootstrap -> bootstrap.bind("test.contract", Runnable.class, context -> () -> { });
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        OperationalModuleRuntimeManager manager = new OperationalModuleRuntimeManager(
            () -> List.of(discovered),
            () -> List.of(first, second),
            TestInternalContracts.binder(registry),
            TestPluginRuntimes.view(List.of("provider-duplicate")),
            List.of("provider-duplicate"));

        OperationalRuntimeException failure =
            assertThrows(OperationalRuntimeException.class, manager::prepare);

        assertEquals("internal_contract.provider_duplicate", failure.diagnosticCode());
    }

    @Test
    void operationalInternalProviderMayRequireDeclaredOwnerCapability() {
        Runnable ownerCapability = () -> { };
        PlatformOperationalModule module = operationalModuleWithoutBindings();
        var descriptor = new OperationalModuleDescriptor(
            new OperationalModuleIdentity("provider-owner-capability", "3.2.0", "runtime-tests"),
            TestRanges.RUNTIME,
            List.of(new OperationalModuleDescriptor.ProvidedInternalContract(
                "test.contract",
                Runnable.class.getName(),
                "1.0.0",
                "test.provider",
                "runtime-tests")),
            List.of(new OperationalModuleDescriptor.RequiredInternalContract(
                "test.contract",
                Runnable.class.getName(),
                TestRanges.V1,
                true,
                "test.contract")),
            java.util.Set.of("test.contract"),
            java.util.Map.of(),
            java.util.Map.of());
        var discovered = new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
            module,
            descriptor,
            module.getClass().getProtectionDomain().getCodeSource().getLocation());
        InternalContractProvider provider =
            bootstrap -> bootstrap.bind(
                "test.contract",
                Runnable.class,
                context -> context.requireOwnerCapability(Runnable.class));
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(Runnable.class, ownerCapability);
        OperationalModuleRuntimeManager manager = new OperationalModuleRuntimeManager(
            () -> List.of(discovered),
            () -> List.of(provider),
            TestInternalContracts.binder(registry),
            TestPluginRuntimes.view(List.of("provider-owner-capability")),
            List.of("provider-owner-capability"));

        var states = manager.prepare();

        assertEquals(PluginLifecycleState.RESOLVED, states.get(0).lifecycleState());
    }

    @Test
    void anOperationalModulesContractGetsNoEventBus() {
        // D125: an operational module owns no data, so its contracts have no outbox to publish to.
        PlatformOperationalModule module = operationalModuleWithoutBindings();
        var descriptor = new OperationalModuleDescriptor(
            new OperationalModuleIdentity("provider-owner-capability", "3.2.0", "runtime-tests"),
            TestRanges.RUNTIME,
            List.of(new OperationalModuleDescriptor.ProvidedInternalContract(
                "test.contract",
                Runnable.class.getName(),
                "1.0.0",
                "test.provider",
                "runtime-tests")),
            List.of(),
            java.util.Set.of(),
            java.util.Map.of(),
            java.util.Map.of());
        var discovered = new ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule(
            module,
            descriptor,
            module.getClass().getProtectionDomain().getCodeSource().getLocation());
        InternalContractProvider provider =
            bootstrap -> bootstrap.bind(
                "test.contract",
                Runnable.class,
                context -> {
                    context.requireOwnerCapability(io.runtime.sdk.capability.EventBusCapability.class);
                    return () -> { };
                });
        io.runtime.sdk.capability.EventBusCapability bus = new io.runtime.sdk.capability.EventBusCapability() {
            @Override
            public void publishIntegration(io.runtime.sdk.event.IntegrationEvent event) {
            }
        };
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(io.runtime.sdk.capability.EventBusCapability.class, bus);
        io.runtime.orchestrator.persistence.OwnerPersistenceProvider persistence =
            new io.runtime.orchestrator.persistence.OwnerPersistenceProvider() {
                @Override
                public java.util.Optional<io.runtime.sdk.capability.PersistenceCapability> forOwner(String owner) {
                    return java.util.Optional.empty();
                }

                @Override
                public java.util.Optional<io.runtime.sdk.capability.EventBusCapability> eventBusFor(String owner) {
                    return java.util.Optional.of(bus);
                }
            };
        OperationalModuleRuntimeManager manager = new OperationalModuleRuntimeManager(
            () -> List.of(discovered),
            () -> List.of(provider),
            TestInternalContracts.binder(registry, persistence),
            TestPluginRuntimes.view(List.of("provider-owner-capability")),
            List.of("provider-owner-capability"));

        OperationalRuntimeException refused = assertThrows(OperationalRuntimeException.class, manager::prepare);

        assertEquals("internal_contract.factory_failed", refused.diagnosticCode());
        assertEquals("internal_contract.owner_capability_undeclared",
            ((OperationalRuntimeException) refused.getCause()).diagnosticCode());
    }

    private OperationalModuleRuntimeManager manager(
            java.util.function.Supplier<List<ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule>>
                discovery,
            List<String> required) {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        return new OperationalModuleRuntimeManager(
            discovery,
            List::of,
            TestInternalContracts.binder(registry),
            TestPluginRuntimes.view(required),
            required);
    }

    private OperationalModuleDescriptor descriptor(String id) {
        var endpoint = new OperationalModuleDescriptor.EndpointDeclaration(
            "runtime.status.v1",
            "GET",
            "/api/platform/runtime/status",
            "runtime.status",
            TestEndpointAccessPolicies.platform("platform:runtime:read"),
            new EndpointContract("brix://schemas/test-endpoints/no-request/1.0.0",
                "brix://schemas/test-endpoints/thing/1.0.0", 200));
        return new OperationalModuleDescriptor(
            new OperationalModuleIdentity(id, "3.2.0", "runtime-tests"),
            TestRanges.RUNTIME,
            List.of(),
            List.of(),
            java.util.Set.of(),
            java.util.Map.of(endpoint.endpointId(), endpoint),
            java.util.Map.of());
    }

    private OperationalModuleDescriptor providerDescriptor(String id) {
        return new OperationalModuleDescriptor(
            new OperationalModuleIdentity(id, "3.2.0", "runtime-tests"),
            TestRanges.RUNTIME,
            List.of(new OperationalModuleDescriptor.ProvidedInternalContract(
                "test.contract",
                Runnable.class.getName(),
                "1.0.0",
                "test.provider",
                "runtime-tests")),
            List.of(),
            java.util.Set.of(),
            java.util.Map.of(),
            java.util.Map.of());
    }

    private OperationalModuleDescriptor descriptorWithTask(String id) {
        var endpoint = new OperationalModuleDescriptor.EndpointDeclaration(
            "runtime.status.v1",
            "GET",
            "/api/platform/runtime/status",
            "runtime.status",
            TestEndpointAccessPolicies.platform("platform:runtime:read"),
            new EndpointContract("brix://schemas/test-endpoints/no-request/1.0.0",
                "brix://schemas/test-endpoints/thing/1.0.0", 200));
        var task = new OperationalModuleDescriptor.TaskDeclaration(
            "runtime.task.v1",
            "runtime.task",
            "task-platform",
            "plugin-service",
            "every:PT1H",
            "task-standard",
            "task-no-overlap",
            "task-no-retry",
            "task-instance-local");
        return new OperationalModuleDescriptor(
            new OperationalModuleIdentity(id, "3.2.0", "runtime-tests"),
            TestRanges.RUNTIME,
            List.of(),
            List.of(),
            java.util.Set.of(),
            java.util.Map.of(endpoint.endpointId(), endpoint),
            java.util.Map.of(task.taskId(), task));
    }

    private PlatformOperationalModule operationalModuleWithoutBindings() {
        return new PlatformOperationalModule() {
            @Override
            public void configure(OperationalBootstrapContext bootstrap) {
            }

            @Override
            public void onStart(OperationalContext context) {
            }

            @Override
            public void onStop() {
            }

            @Override
            public io.runtime.sdk.plugin.BrixHealth health() {
                return io.runtime.sdk.plugin.BrixHealth.up();
            }
        };
    }

    private static final class CloseableEndpoint implements EndpointHandler<JsonNode, Object>, AutoCloseable {
        private final List<String> closeOrder;
        private final String name;

        private CloseableEndpoint(List<String> closeOrder, String name) {
            this.closeOrder = closeOrder;
            this.name = name;
        }

        @Override
        public CompletionStage<Object> handle(EndpointInvocation<JsonNode> invocation) {
            return CompletableFuture.completedFuture("ok");
        }

        @Override
        public void close() {
            closeOrder.add(name);
        }
    }

    private static final class CloseableTask implements ManagedTask, AutoCloseable {
        private final List<String> closeOrder;
        private final String name;

        private CloseableTask(List<String> closeOrder, String name) {
            this.closeOrder = closeOrder;
            this.name = name;
        }

        @Override
        public CompletionStage<Void> execute(TaskInvocation invocation) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void close() {
            closeOrder.add(name);
        }
    }
}
