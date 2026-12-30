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

import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import io.runtime.orchestrator.bootstrap.HostBootstrapCoordinator;
import io.runtime.orchestrator.bootstrap.HostRuntimeOperationalView;
import io.runtime.orchestrator.bootstrap.ModuleMetrics;
import io.runtime.orchestrator.bootstrap.RuntimeShellFatalAction;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.command.CommandProviders;
import io.runtime.orchestrator.endpoint.PluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.TestEndpointCalls;
import io.runtime.orchestrator.external.ExternalHttpGateway;
import io.runtime.orchestrator.external.ExternalHttpMetrics;
import io.runtime.orchestrator.external.ExternalHttpProperties;
import io.runtime.orchestrator.external.ExternalHttpRuntime;
import io.runtime.orchestrator.external.ExternalHttpTracing;
import io.runtime.orchestrator.external.ExternalServiceDirectory;
import io.runtime.orchestrator.external.ExternalTargetPolicy;
import io.runtime.orchestrator.external.JdkExternalHttpTransport;
import io.runtime.orchestrator.internalcontract.InternalContractBinder;
import io.runtime.orchestrator.internalcontract.TestInternalContracts;
import io.runtime.orchestrator.operational.OperationalModuleRuntimeManager;
import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.query.QueryRuntime;
import io.runtime.orchestrator.task.TaskProperties;
import io.runtime.sdk.capability.registry.CapabilityRegistry;
import io.runtime.sdk.internalcontract.InternalContractProvider;
import io.runtime.sdk.plugin.BrixPlugin;

/** The host's plugin manager and plugin context with the parts a test names, and the host's way to start plugins. */
public final class TestPluginRuntimes {

    private TestPluginRuntimes() {
    }

    /** The plugin manager of a host whose plugins have no database, internal contracts or queries. */
    public static PluginRuntimeManager manager(Supplier<List<BrixPlugin>> discovery,
            PluginRuntimeManager.PluginRuntimeDescriptorResolver descriptors, CapabilityRegistry capabilities,
            Collection<String> required) {
        return manager(discovery, descriptors, capabilities, required, List::of, null);
    }

    /** The plugin manager of a host whose plugins have no database or queries. */
    public static PluginRuntimeManager manager(Supplier<List<BrixPlugin>> discovery,
            PluginRuntimeManager.PluginRuntimeDescriptorResolver descriptors, CapabilityRegistry capabilities,
            Collection<String> required, Supplier<List<InternalContractProvider>> providers,
            InternalContractBinder contracts) {
        return manager(discovery, descriptors, capabilities, required, providers, contracts,
            OwnerPersistenceProvider.none());
    }

    /** The plugin manager of a host whose plugins have no queries. */
    public static PluginRuntimeManager manager(Supplier<List<BrixPlugin>> discovery,
            PluginRuntimeManager.PluginRuntimeDescriptorResolver descriptors, CapabilityRegistry capabilities,
            Collection<String> required, Supplier<List<InternalContractProvider>> providers,
            InternalContractBinder contracts, OwnerPersistenceProvider owners) {
        return manager(discovery, descriptors, capabilities, required, providers, contracts, owners,
            QueryRuntime.unconfigured());
    }

    /** The plugin manager of a host, with the default limits on tasks and without external services. */
    public static PluginRuntimeManager manager(Supplier<List<BrixPlugin>> discovery,
            PluginRuntimeManager.PluginRuntimeDescriptorResolver descriptors, CapabilityRegistry capabilities,
            Collection<String> required, Supplier<List<InternalContractProvider>> providers,
            InternalContractBinder contracts, OwnerPersistenceProvider owners, QueryRuntime queries) {
        return new PluginRuntimeManager(discovery, descriptors, capabilities, required, providers, contracts, owners,
            queries, new TaskProperties().limits(), noExternalServices(), () -> true);
    }

    /** The plugin manager of a host with nothing for its plugins: no database, query or relay. */
    public static PluginRuntimeManager managerWithoutRelay(Supplier<List<BrixPlugin>> discovery,
            PluginRuntimeManager.PluginRuntimeDescriptorResolver descriptors, Collection<String> required) {
        return new PluginRuntimeManager(discovery, descriptors, new DefaultCapabilityRegistry(), required, List::of,
            null, OwnerPersistenceProvider.none(), QueryRuntime.unconfigured(), new TaskProperties().limits(),
            noExternalServices(), () -> false);
    }

    /** The external calls of a host whose directory is empty. */
    public static ExternalHttpRuntime noExternalServices() {
        return new ExternalHttpRuntime(ExternalServiceDirectory.of(Map.of(), false),
            new ExternalHttpGateway(new ExternalHttpProperties().limits(), new JdkExternalHttpTransport(),
                new ExternalTargetPolicy(List.of()), ExternalHttpTracing.NOOP, ExternalHttpMetrics.NOOP), () -> false);
    }

    /** The context of a plugin without a database on a host whose plugins provide no command. */
    public static DefaultPluginContext context(PluginRuntimeDescriptor descriptor, CapabilityRegistry capabilities) {
        return context(descriptor, capabilities, OwnerPersistenceProvider.none());
    }

    /** The context of a plugin on a host whose plugins provide no command. */
    public static DefaultPluginContext context(PluginRuntimeDescriptor descriptor, CapabilityRegistry capabilities,
            OwnerPersistenceProvider owners) {
        return context(descriptor, capabilities, owners, mock(CommandProviders.class));
    }

    /** The context of a plugin on a host without queries and external services. */
    public static DefaultPluginContext context(PluginRuntimeDescriptor descriptor, CapabilityRegistry capabilities,
            OwnerPersistenceProvider owners, CommandProviders commands) {
        return new DefaultPluginContext(descriptor, capabilities, owners, QueryRuntime.unconfigured(), commands,
            noExternalServices());
    }

    /** Starts the plugins as a host without operational modules does, and returns their states. */
    public static List<PluginRuntimeState> start(PluginRuntimeManager plugins) {
        host(plugins).start();
        return plugins.states();
    }

    /** Starts the plugins so, publishing their endpoints to {@code dispatcher}. */
    public static List<PluginRuntimeState> start(PluginRuntimeManager plugins, PluginEndpointDispatcher dispatcher) {
        host(plugins, dispatcher).start();
        return plugins.states();
    }

    /** The coordinator of a host without operational modules and with a dispatcher of its own. */
    public static HostBootstrapCoordinator host(PluginRuntimeManager plugins) {
        return host(plugins, TestEndpointCalls.dispatcher(Duration.ofSeconds(5)));
    }

    /** The coordinator of a host without operational modules whose process ends with {@code end}. */
    public static HostBootstrapCoordinator host(PluginRuntimeManager plugins, RuntimeShellFatalAction end) {
        return host(plugins, TestEndpointCalls.dispatcher(Duration.ofSeconds(5)), end);
    }

    /** The coordinator of a host without operational modules. */
    public static HostBootstrapCoordinator host(PluginRuntimeManager plugins, PluginEndpointDispatcher dispatcher) {
        return host(plugins, dispatcher, reason -> { });
    }

    /** What the operational modules see of a host whose messages nobody looks at. */
    public static HostRuntimeOperationalView view(Collection<String> required) {
        return new HostRuntimeOperationalView(required, mock(RuntimeMessageView.class));
    }

    private static HostBootstrapCoordinator host(PluginRuntimeManager plugins, PluginEndpointDispatcher dispatcher,
            RuntimeShellFatalAction end) {
        HostRuntimeOperationalView view = view(List.of());
        return new HostBootstrapCoordinator(plugins, new OperationalModuleRuntimeManager(List::of, List::of,
            TestInternalContracts.binder(new DefaultCapabilityRegistry()), view, List.of()), dispatcher, view,
            end, ModuleMetrics.NOOP);
    }
}
