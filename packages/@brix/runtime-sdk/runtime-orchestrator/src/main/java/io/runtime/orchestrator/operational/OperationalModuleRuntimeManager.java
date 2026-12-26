/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.operational;

import java.net.URL;
import java.security.CodeSource;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.runtime.manifest.version.ArtifactVersion;
import io.runtime.manifest.version.SemVer;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.EndpointRouteDeclaration;
import io.runtime.orchestrator.endpoint.TypedEndpointRules;
import io.runtime.orchestrator.internalcontract.InternalContractBinder;
import io.runtime.orchestrator.invocation.FatalErrors;
import io.runtime.orchestrator.task.TaskPolicies;
import io.runtime.orchestrator.task.TaskProvider;
import io.runtime.orchestrator.task.TaskProviders;
import io.runtime.sdk.internalcontract.InternalContractProvider;
import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.ManagedTask;
import io.runtime.sdk.plugin.PluginLifecycleState;

/**
 * Drives O0-O8 for platform operational modules without Spring business wiring.
 *
 * <p>{@link #prepare()} stops at O7 with all entries unpublished. The Host
 * coordinator owns B3 and calls {@link #markPublished()} only after atomically
 * installing the complete Plugin/Operational Host entry snapshot.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public final class OperationalModuleRuntimeManager {

    private static final Logger log = LoggerFactory.getLogger(OperationalModuleRuntimeManager.class);

    private final Supplier<List<ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule>> discovery;
    private final Supplier<List<InternalContractProvider>> internalProviderDiscovery;
    private final InternalContractBinder internalContracts;
    private final RuntimeOperationalView runtimeView;
    private final Set<String> requiredModuleIds;
    private final Map<String, ManagedModule> modules = new LinkedHashMap<>();
    private boolean prepared;
    private boolean started;
    private boolean published;

    /**
     * Creates an operational Runtime manager.
     *
     * @param discovery operational module discovery
     * @param internalProviderDiscovery internal contract provider discovery
     * @param internalContracts internal contract binder
     * @param runtimeView read-only Host Runtime view
     * @param requiredModuleIds Composition-required operational module ids
     */
    public OperationalModuleRuntimeManager(
            Supplier<List<ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule>> discovery,
            Supplier<List<InternalContractProvider>> internalProviderDiscovery,
            InternalContractBinder internalContracts,
            RuntimeOperationalView runtimeView,
            Collection<String> requiredModuleIds) {
        this.discovery = Objects.requireNonNull(discovery, "discovery must not be null");
        this.internalProviderDiscovery = Objects.requireNonNull(
            internalProviderDiscovery,
            "internalProviderDiscovery must not be null");
        this.internalContracts = Objects.requireNonNull(internalContracts, "internalContracts must not be null");
        this.runtimeView = Objects.requireNonNull(runtimeView, "runtimeView must not be null");
        this.requiredModuleIds = normalize(requiredModuleIds);
    }

    /**
     * Executes O0-O3 while keeping every Handler uncreated and every entry unpublished.
     *
     * @return immutable states
     */
    public synchronized List<OperationalModuleRuntimeState> prepare() {
        if (prepared) {
            throw new OperationalRuntimeException(
                "operational.bootstrap.repeated",
                "Operational Runtime bootstrap has already been prepared");
        }
        prepared = true;
        SemVer runtime = ArtifactVersion.read("runtime-orchestrator", getClass().getClassLoader());
        List<ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule> discovered =
            Objects.requireNonNull(discovery.get(), "Operational discovery returned null").stream()
                .sorted(java.util.Comparator.comparing(item -> item.descriptor().identity().moduleId()))
                .toList();
        for (ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule item : discovered) {
            String id = item.descriptor().identity().moduleId();
            if (modules.putIfAbsent(id, new ManagedModule(item)) != null) {
                throw failure("operational.module.duplicate", "Duplicate operational module id: " + id);
            }
        }
        verifyRequiredProviders();
        for (ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule module : discovered) {
            validateRuntimeRange(module.descriptor(), runtime);
        }
        bindProvidedContracts(discovered, internalProviderDiscovery.get());
        internalContracts.activateAndFreeze();
        for (ManagedModule module : new ArrayList<>(modules.values())) {
            try {
                prepareModule(module);
            } catch (Throwable e) {
                failModuleDuringStartup(module, e);
            }
        }
        return states();
    }

    /**
     * Executes O4-O7 after the Host B2 barrier has accepted the complete candidate set.
     *
     * @return immutable states
     */
    public synchronized List<OperationalModuleRuntimeState> startPrepared() {
        if (!prepared || started) {
            throw failure(
                "operational.start.invalid_state",
                "Operational Runtime modules are not in the prepared state");
        }
        started = true;
        for (ManagedModule module : resolvedModules()) {
            try {
                startModule(module);
            } catch (Throwable e) {
                failModuleDuringStartup(module, e);
            }
        }
        return states();
    }

    /**
     * Returns handler-free route declarations for the Host B2 barrier.
     *
     * @return immutable route declarations
     */
    public synchronized List<EndpointRouteDeclaration> preparedRouteDeclarations() {
        if (!prepared) {
            throw failure("operational.routes.invalid_state", "Operational modules are not prepared");
        }
        List<EndpointRouteDeclaration> declarations = new ArrayList<>();
        for (ManagedModule module : resolvedModules()) {
            for (OperationalModuleDescriptor.EndpointDeclaration endpoint
                    : module.descriptor.endpoints().values()) {
                declarations.add(new EndpointRouteDeclaration(
                    module.id(),
                    endpoint.endpointId(),
                    endpoint.method(),
                    endpoint.path(),
                    endpoint.accessPolicy().authentication()));
            }
        }
        return List.copyOf(declarations);
    }

    /**
     * Returns prepared HTTP entries for global B2 reservation.
     *
     * @return immutable routes
     */
    public synchronized List<EndpointRoute> preparedRoutes() {
        List<EndpointRoute> routes = new ArrayList<>();
        for (ManagedModule module : modules.values()) {
            if (module.state.lifecycleState() == PluginLifecycleState.STARTED) {
                routes.addAll(module.routes);
            }
        }
        return List.copyOf(routes);
    }

    /**
     * Completes O8 after the Host coordinator commits the global entry snapshot.
     */
    public synchronized void markPublished() {
        if (!started || published) {
            throw failure("operational.publication.invalid_state", "Operational publication state is invalid");
        }
        for (ManagedModule module : modules.values()) {
            if (module.state.lifecycleState() == PluginLifecycleState.STARTED) {
                BrixHealth health = healthOnceStarted(module);
                module.state = state(module, true, health.isReadyStatus(), health, "operational.started");
            }
        }
        published = true;
    }

    /**
     * Returns derived readiness for required operational modules.
     *
     * @return readiness
     */
    public synchronized boolean ready() {
        if (!published) {
            return requiredModuleIds.isEmpty() && modules.isEmpty();
        }
        for (String id : requiredModuleIds) {
            ManagedModule module = modules.get(id);
            if (module == null || !module.state.ready()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Drains and stops modules in deterministic reverse order.
     */
    public synchronized void stop() {
        published = false;
        List<ManagedModule> ordered = new ArrayList<>(modules.values());
        for (int index = ordered.size() - 1; index >= 0; index--) {
            ManagedModule module = ordered.get(index);
            if (module.state.lifecycleState() == PluginLifecycleState.STOPPED) {
                continue;
            }
            boolean providerStarted = shouldStopProvider(module.state.lifecycleState());
            module.state = state(
                module,
                false,
                false,
                module.state.health(),
                "operational.draining",
                PluginLifecycleState.DRAINING);
            if (providerStarted) {
                safeStop(module);
            }
            releaseResources(module);
            module.state = state(
                module,
                false,
                false,
                module.state.health(),
                "operational.stopped",
                PluginLifecycleState.STOPPED);
        }
    }

    /**
     * Returns immutable module states.
     *
     * @return states
     */
    public synchronized List<OperationalModuleRuntimeState> states() {
        return modules.values().stream().map(module -> module.state).toList();
    }

    private List<ManagedModule> resolvedModules() {
        return modules.values().stream()
            .filter(module -> module.state.lifecycleState() == PluginLifecycleState.RESOLVED).toList();
    }

    private void prepareModule(ManagedModule module) {
        module.state = state(
            module,
            false,
            false,
            BrixHealth.unknown("Resolved"),
            "operational.resolved",
            PluginLifecycleState.RESOLVED);

        DefaultOperationalBootstrapContext bootstrap = new DefaultOperationalBootstrapContext(module.descriptor);
        module.provider.configure(bootstrap);
        bootstrap.validateBidirectionalConsistency();
        module.bootstrap = bootstrap;

        DefaultOperationalContext context = new DefaultOperationalContext(
            module.descriptor,
            runtimeView,
            internalContracts);
        for (OperationalModuleDescriptor.RequiredInternalContract requirement
                : module.descriptor.requiredContracts()) {
            Class<?> type = loadType(requirement.contractType(), module.provider.getClass().getClassLoader());
            requireUntyped(requirement, type);
        }
        module.context = context;
    }

    private static void validateRuntimeRange(OperationalModuleDescriptor descriptor, SemVer runtime) {
        if (!descriptor.runtimeRange().contains(runtime)) {
            throw failure(
                "operational.runtime.version_mismatch",
                "Operational module '" + descriptor.identity().moduleId() + "' supports runtime-orchestrator "
                    + descriptor.runtimeRange() + ", but this host carries " + runtime);
        }
    }

    private void startModule(ManagedModule module) {
        createEntries(module, module.context);
        module.state = state(
            module,
            false,
            false,
            BrixHealth.unknown("Wired"),
            "operational.wired",
            PluginLifecycleState.WIRED);
        module.provider.onStart(module.context);
        BrixHealth health = health(module);
        module.state = state(
            module,
            false,
            false,
            health,
            "operational.started",
            PluginLifecycleState.STARTED);
        if (isRequired(module) && !health.isReadyStatus()) {
            throw failure("operational.health.not_ready", "Required operational module '" + module.id()
                + "' is not healthy: " + health.status() + " (" + health.message() + ")");
        }
    }

    private void createEntries(ManagedModule module, OperationalContext context) {
        Map<String, EndpointHandler<?, ?>> handlers = new LinkedHashMap<>();
        for (Map.Entry<String, OperationalHandlerFactory<? extends EndpointHandler<?, ?>>> entry
                : module.bootstrap.endpointFactories().entrySet()) {
            EndpointHandler<?, ?> handler = Objects.requireNonNull(
                entry.getValue().create(context),
                "Operational endpoint factory returned null");
            module.resources.addFirst(handler);
            handlers.put(entry.getKey(), handler);
        }
        Map<String, ManagedTask> tasks = new LinkedHashMap<>();
        for (Map.Entry<String, OperationalHandlerFactory<? extends ManagedTask>> entry
                : module.bootstrap.taskFactories().entrySet()) {
            ManagedTask task = Objects.requireNonNull(
                entry.getValue().create(context),
                "Operational task factory returned null");
            module.resources.addFirst(task);
            tasks.put(entry.getKey(), task);
        }
        List<EndpointRoute> routes = new ArrayList<>();
        for (OperationalModuleDescriptor.EndpointDeclaration declaration
                : module.descriptor.endpoints().values()) {
            EndpointContract contract = contractOf(module, declaration);
            EndpointHandler<?, ?> handler = handlers.get(declaration.handlerId());
            // Root BRX-RS-HOST-014; idempotency design D78: the rules of a plugin's endpoint.
            TypedEndpointRules.problem(handler, contract, module.provider.getClass().getClassLoader())
                .ifPresent(problem -> {
                    throw failure("operational.endpoint.invalid", "Operational module '" + module.id() + "' endpoint '"
                        + declaration.endpointId() + "' " + problem);
                });
            routes.add(new EndpointRoute(
                module.id(),
                declaration.endpointId(),
                declaration.method(),
                declaration.path(),
                declaration.accessPolicy(),
                handler,
                contract));
        }
        module.routes = List.copyOf(routes);
        for (OperationalModuleDescriptor.TaskDeclaration declaration : module.descriptor.tasksByHandlerId().values()) {
            // No owner persistence holds a task-run table for an operational module: its tasks run on every host.
            if (!TaskPolicies.IDEMPOTENCY_LOCAL.equals(declaration.idempotencyPolicyRef())) {
                throw failure("operational.task.idempotency", "Operational task " + declaration.taskId()
                    + " runs on every host and declares " + TaskPolicies.IDEMPOTENCY_LOCAL);
            }
        }
        module.tasks = Map.copyOf(tasks);
    }

    /**
     * Returns the tasks of the started operational modules, for the runtime's scheduler (standard-link plan L6.6).
     *
     * @return the modules' tasks
     */
    public TaskProviders taskProviders() {
        return new TaskProviders() {
            @Override
            public boolean ready() {
                synchronized (OperationalModuleRuntimeManager.this) {
                    return published && OperationalModuleRuntimeManager.this.ready();
                }
            }

            @Override
            public List<TaskProvider> tasks() {
                synchronized (OperationalModuleRuntimeManager.this) {
                    List<TaskProvider> tasks = new ArrayList<>();
                    for (ManagedModule module : modules.values()) {
                        if (!module.state.ready()) {
                            continue;
                        }
                        module.tasks.forEach((handlerId, task) -> {
                            OperationalModuleDescriptor.TaskDeclaration declaration =
                                module.descriptor.tasksByHandlerId().get(handlerId);
                            if (declaration != null) {
                                tasks.add(new TaskProvider(module.id(), declaration.provided(), task));
                            }
                        });
                    }
                    return List.copyOf(tasks);
                }
            }
        };
    }

    private void bindProvidedContracts(
            List<ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule> discovered,
            List<InternalContractProvider> providers) {
        List<InternalContractProvider> available = providers == null ? List.of() : List.copyOf(providers);
        for (ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule module : discovered) {
            List<InternalContractProvider> sameArtifact = available.stream()
                .filter(provider -> module.artifactCodeSource().equals(codeSource(provider.getClass())))
                .toList();
            boolean provides = !module.descriptor().providedContracts().isEmpty();
            if (provides && sameArtifact.size() != 1) {
                throw failure(
                    sameArtifact.isEmpty()
                        ? "internal_contract.provider_missing"
                        : "internal_contract.provider_duplicate",
                    "Operational module '" + module.descriptor().identity().moduleId() + "' provides internal contracts, so "
                        + "its artifact must publish exactly one InternalContractProvider, and it publishes "
                        + sameArtifact.size());
            }
            if (!provides && !sameArtifact.isEmpty()) {
                throw failure(
                    "internal_contract.provider_undeclared",
                    "The artifact of operational module '" + module.descriptor().identity().moduleId()
                        + "' publishes an InternalContractProvider, but its descriptor provides no internal contract");
            }
            if (provides) {
                internalContracts.bind(
                    module.descriptor(),
                    sameArtifact.get(0),
                    providedInternalContractTypes(module));
            }
        }
    }

    private Set<Class<?>> providedInternalContractTypes(
            ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule module) {
        Set<Class<?>> types = new LinkedHashSet<>();
        ClassLoader loader = module.provider().getClass().getClassLoader();
        for (OperationalModuleDescriptor.ProvidedInternalContract declaration
                : module.descriptor().providedContracts()) {
            try {
                types.add(Class.forName(declaration.contractType(), false, loader));
            } catch (ClassNotFoundException e) {
                throw failure(
                    "internal_contract.type_missing",
                    "Operational module internal contract type is unavailable: "
                        + declaration.contractType(),
                    e);
            }
        }
        return Set.copyOf(types);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void requireUntyped(
            OperationalModuleDescriptor.RequiredInternalContract requirement,
            Class<?> type) {
        internalContracts.require(requirement, (Class) type);
    }

    private void failModuleDuringStartup(ManagedModule module, Throwable cause) {
        FatalErrors.rethrow(cause);
        String reason = cause instanceof OperationalRuntimeException ? cause.getMessage() : cause.toString();
        boolean providerStarted = shouldStopProvider(module.state.lifecycleState());
        module.state = state(
            module,
            false,
            false,
            BrixHealth.down("Startup failed"),
            cause instanceof OperationalRuntimeException operational
                ? operational.diagnosticCode()
                : "operational.start_failed",
            PluginLifecycleState.FAILED);
        if (providerStarted) {
            safeStop(module);
        }
        releaseResources(module);
        module.state = state(
            module,
            false,
            false,
            BrixHealth.down("Startup failed"),
            module.state.diagnosticCode(),
            PluginLifecycleState.STOPPED);
        if (isRequired(module)) {
            throw cause instanceof OperationalRuntimeException refused
                ? refused
                : failure("operational.start_failed",
                    "Required operational module '" + module.id() + "' failed to start: " + reason, cause);
        }
        log.warn("event=module.not_loaded module={} reason={}", module.id(), reason, cause);
    }

    private void verifyRequiredProviders() {
        Set<String> missing = new LinkedHashSet<>(requiredModuleIds);
        missing.removeAll(modules.keySet());
        if (!missing.isEmpty()) {
            throw failure(
                "operational.required_provider_missing",
                "Required operational provider(s) missing: " + missing);
        }
    }

    private BrixHealth health(ManagedModule module) {
        BrixHealth health = module.provider.health();
        if (health == null) {
            throw failure("operational.health.null", "Operational module '" + module.id() + "' returned null health");
        }
        return health;
    }

    /**
     * The health of a module whose entries are open. One that cannot say how it is, is not ready, which stops the host
     * only when it requires the module.
     */
    private BrixHealth healthOnceStarted(ManagedModule module) {
        try {
            return health(module);
        } catch (Throwable e) {
            FatalErrors.rethrow(e);
            log.warn("event=module.health_failed module={} reason={}", module.id(), e.toString(), e);
            return BrixHealth.down(e.toString());
        }
    }

    private void safeStop(ManagedModule module) {
        try {
            module.provider.onStop();
        } catch (Throwable e) {
            // Running out of memory too: the modules after this one are still to be stopped.
            log.warn("Operational module '{}' failed during stop: {}", module.id(), e.toString(), e);
        }
    }

    private void releaseResources(ManagedModule module) {
        while (!module.resources.isEmpty()) {
            Object resource = module.resources.removeFirst();
            if (resource instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Throwable e) {
                    log.warn(
                        "Operational module '{}' failed to close Runtime-managed resource: {}",
                        module.id(),
                        e.getMessage(),
                        e);
                }
            }
        }
        module.routes = List.of();
        module.tasks = Map.of();
    }

    private boolean isRequired(ManagedModule module) {
        return requiredModuleIds.contains(module.id());
    }

    private boolean shouldStopProvider(PluginLifecycleState lifecycleState) {
        return lifecycleState == PluginLifecycleState.WIRED
            || lifecycleState == PluginLifecycleState.STARTED
            || lifecycleState == PluginLifecycleState.DRAINING;
    }

    private OperationalModuleRuntimeState state(
            ManagedModule module,
            boolean entriesPublished,
            boolean ready,
            BrixHealth health,
            String diagnosticCode) {
        return state(
            module,
            entriesPublished,
            ready,
            health,
            diagnosticCode,
            module.state.lifecycleState());
    }

    private OperationalModuleRuntimeState state(
            ManagedModule module,
            boolean entriesPublished,
            boolean ready,
            BrixHealth health,
            String diagnosticCode,
            PluginLifecycleState lifecycleState) {
        return new OperationalModuleRuntimeState(
            module.descriptor.identity(),
            lifecycleState,
            entriesPublished,
            ready,
            health,
            diagnosticCode);
    }

    private static Class<?> loadType(String name, ClassLoader classLoader) {
        try {
            return Class.forName(name, false, classLoader);
        } catch (ClassNotFoundException e) {
            throw failure(
                "internal_contract.type_missing",
                "Internal contract type is unavailable: " + name,
                e);
        }
    }

    private static URL codeSource(Class<?> type) {
        CodeSource source = type.getProtectionDomain().getCodeSource();
        return source != null ? source.getLocation() : null;
    }

    private static Set<String> normalize(Collection<String> values) {
        if (values == null) {
            return Set.of();
        }
        return values.stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(value -> !value.isEmpty())
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** Idempotency design D79: the owner of the write contract keeps the record, if it allows for that. */
    private EndpointContract contractOf(ManagedModule module, OperationalModuleDescriptor.EndpointDeclaration declaration) {
        EndpointContract contract = declaration.contract();
        if (contract.replay() == null) {
            return contract;
        }
        String writeContract = contract.replay().writeContract();
        return contract.writingTo(internalContracts.replayableWritesOwner(writeContract).orElseThrow(() -> failure(
            "operational.endpoint.invalid", "Operational module '" + module.id() + "' endpoint '"
                + declaration.endpointId() + "' writes through '" + writeContract + "', whose provider declares no "
                + "replayableWrites")));
    }

    private static OperationalRuntimeException failure(String code, String message) {
        return new OperationalRuntimeException(code, message);
    }

    private static OperationalRuntimeException failure(String code, String message, Throwable cause) {
        return new OperationalRuntimeException(code, message, cause);
    }

    private static final class ManagedModule {
        private final PlatformOperationalModule provider;
        private final OperationalModuleDescriptor descriptor;
        private DefaultOperationalBootstrapContext bootstrap;
        private OperationalContext context;
        private List<EndpointRoute> routes = List.of();
        private Map<String, ManagedTask> tasks = Map.of();
        private final Deque<Object> resources = new ArrayDeque<>();
        private OperationalModuleRuntimeState state;

        private ManagedModule(
                ServiceLoaderOperationalModuleDiscovery.DiscoveredOperationalModule discovered) {
            this.provider = discovered.provider();
            this.descriptor = discovered.descriptor();
            this.state = new OperationalModuleRuntimeState(
                descriptor.identity(),
                PluginLifecycleState.DISCOVERED,
                false,
                false,
                BrixHealth.unknown("Discovered"),
                "operational.discovered");
        }

        private String id() {
            return descriptor.identity().moduleId();
        }
    }
}
