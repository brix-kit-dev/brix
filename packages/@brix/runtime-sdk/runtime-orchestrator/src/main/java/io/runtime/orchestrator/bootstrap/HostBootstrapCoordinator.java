/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.EndpointRouteDeclaration;
import io.runtime.orchestrator.endpoint.EndpointRouteValidator;
import io.runtime.orchestrator.endpoint.PluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.operational.OperationalModuleRuntimeManager;
import io.runtime.orchestrator.operational.OperationalModuleRuntimeState;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.plugin.PluginRuntimeState;
import io.runtime.sdk.plugin.PluginLifecycleState;

/**
 * Owns H0-H4, B0-B3, and the single Plugin/Operational Host entry commit.
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public final class HostBootstrapCoordinator {

    private static final Logger log = LoggerFactory.getLogger(HostBootstrapCoordinator.class);
    /** How deep a failure's causes are looked through. */
    private static final int CAUSES = 32;

    private final PluginRuntimeManager plugins;
    private final OperationalModuleRuntimeManager operationalModules;
    private final PluginEndpointDispatcher endpointDispatcher;
    private final HostRuntimeOperationalView runtimeView;
    private final RuntimeShellFatalAction processFatalAction;
    private final ModuleMetrics metrics;
    private RuntimeShellBootstrapHandle handle;

    /**
     * Creates a Host bootstrap coordinator.
     *
     * @param plugins plugin manager
     * @param operationalModules operational module manager
     * @param endpointDispatcher single L2B HTTP dispatcher
     * @param runtimeView Host Runtime view
     * @param processFatalAction Standalone/Local process-wrapper fatal action;
     *                           Embedded callers pass a no-op and observe the fatal future
     * @param metrics reports which modules the host runs
     */
    public HostBootstrapCoordinator(
            PluginRuntimeManager plugins,
            OperationalModuleRuntimeManager operationalModules,
            PluginEndpointDispatcher endpointDispatcher,
            HostRuntimeOperationalView runtimeView,
            RuntimeShellFatalAction processFatalAction,
            ModuleMetrics metrics) {
        this.plugins = Objects.requireNonNull(plugins, "plugins must not be null");
        this.operationalModules = Objects.requireNonNull(
            operationalModules,
            "operationalModules must not be null");
        this.endpointDispatcher = Objects.requireNonNull(
            endpointDispatcher,
            "endpointDispatcher must not be null");
        this.runtimeView = Objects.requireNonNull(runtimeView, "runtimeView must not be null");
        this.processFatalAction = Objects.requireNonNull(
            processFatalAction,
            "processFatalAction must not be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics must not be null");
    }

    /**
     * Executes bootstrap and atomically publishes one deterministic HTTP entry snapshot.
     *
     * @return one-shot bootstrap handle
     */
    public synchronized RuntimeShellBootstrapHandle start() {
        if (handle != null) {
            throw new IllegalStateException("Host bootstrap has already been started");
        }
        RuntimeShellBootstrapHandle candidate = new RuntimeShellBootstrapHandle(this::ready, this::stop);
        handle = candidate;
        try {
            plugins.prepare();
            operationalModules.prepare();
            List<EndpointRouteDeclaration> pluginDeclarations = plugins.preparedRouteDeclarations();
            EndpointRouteValidator.validatePluginRoutes(pluginDeclarations);
            List<EndpointRouteDeclaration> declarations = new ArrayList<>(pluginDeclarations);
            declarations.addAll(operationalModules.preparedRouteDeclarations());
            declarations.sort(Comparator
                .comparing(EndpointRouteDeclaration::method)
                .thenComparing(EndpointRouteDeclaration::path)
                .thenComparing(EndpointRouteDeclaration::ownerId)
                .thenComparing(EndpointRouteDeclaration::endpointId));
            EndpointRouteValidator.validateOpenRoutes(declarations);
            EndpointRouteValidator.validate(List.copyOf(declarations));
            TenantGrantTable grants = plugins.preparedGrantTable();
            plugins.startPrepared();
            operationalModules.startPrepared();
            List<EndpointRoute> routes = new ArrayList<>(plugins.preparedRoutes());
            routes.addAll(operationalModules.preparedRoutes());
            routes.sort(Comparator
                .comparing(EndpointRoute::method)
                .thenComparing(EndpointRoute::path)
                .thenComparing(EndpointRoute::pluginId)
                .thenComparing(EndpointRoute::endpointId));
            endpointDispatcher.replaceSnapshot(List.copyOf(routes), grants);
            plugins.markPublished();
            operationalModules.markPublished();
            runtimeView.published();
            runtimeView.ready(ready());
            if (!ready()) {
                throw new IllegalStateException(
                    "Required Runtime Shell modules did not reach readiness; not ready: " + notReady());
            }
            plugins.states().forEach(state -> metrics.hostStarted(
                state.identity().pluginId(), state.lifecycleState() == PluginLifecycleState.STARTED));
            operationalModules.states().forEach(state -> metrics.hostStarted(
                state.identity().moduleId(), state.lifecycleState() == PluginLifecycleState.STARTED));
            candidate.completeReady();
            return candidate;
        } catch (Throwable e) {
            log.error("event=host.start_failed reason={}", reason(e), e);
            endpointDispatcher.clear();
            runtimeView.ready(false);
            candidate.completeStartupFailure(e);
            operationalModules.stop();
            plugins.stop();
            throw e;
        }
    }

    /**
     * Reports a required module terminal failure exactly once.
     *
     * <p>All new HTTP entry admission is closed before module drain and before
     * the fatal future completes and the process-wrapper callback is invoked.
     * Both run without this coordinator's lock: whoever ends the process there
     * waits for the shutdown hooks, and they stop the modules here.</p>
     *
     * @param errorCode stable fatal code
     * @param moduleId failed module id
     */
    public void requiredModuleFailed(String errorCode, String moduleId) {
        RuntimeShellBootstrapHandle.FatalReason reason =
            new RuntimeShellBootstrapHandle.FatalReason(errorCode, moduleId);
        RuntimeShellBootstrapHandle running;
        synchronized (this) {
            if (handle == null) {
                throw new IllegalStateException("Host bootstrap has not started");
            }
            if (!handle.beginFatal()) {
                return;
            }
            running = handle;
            stop();
        }
        running.completeFatal(reason);
        processFatalAction.onFatal(reason);
    }

    /**
     * Ends the process of a host that did not start (root BRX-RS-LIFE-007, LIFE-017), unless it is embedded (LIFE-018).
     * Runs without the lock, as above.
     */
    void endAfterFailedStart() {
        processFatalAction.onFatal(RuntimeShellBootstrapHandle.START_FAILED);
    }

    /**
     * Returns derived Host readiness.
     *
     * @return readiness
     */
    public synchronized boolean ready() {
        return plugins.ready() && operationalModules.ready();
    }

    /**
     * Returns immutable plugin states.
     *
     * @return plugin states
     */
    public synchronized List<PluginRuntimeState> pluginStates() {
        return plugins.states();
    }

    /**
     * Returns immutable operational module states.
     *
     * @return operational states
     */
    public synchronized List<OperationalModuleRuntimeState> operationalStates() {
        return operationalModules.states();
    }

    RuntimeShellBootstrapHandle currentHandle() {
        return handle;
    }

    /** Each module that is not ready, with what it says of itself. */
    private String notReady() {
        List<String> found = new ArrayList<>();
        plugins.states().stream().filter(state -> !state.ready())
            .forEach(state -> found.add(state.identity().pluginId() + " (" + state.health().message() + ")"));
        operationalModules.states().stream().filter(state -> !state.ready())
            .forEach(state -> found.add(state.identity().moduleId() + " (" + state.health().message() + ")"));
        return String.join(", ", found);
    }

    /** What failed and what it came from, in one line: often only a cause names the plugin, and another what it lacks. */
    private static String reason(Throwable failure) {
        StringBuilder reason = new StringBuilder(failure.toString());
        Throwable cause = failure.getCause();
        for (int depth = 0; cause != null && depth < CAUSES; depth++) {
            if (reason.indexOf(cause.toString()) < 0) {
                reason.append("; caused by ").append(cause);
            }
            cause = cause.getCause();
        }
        return reason.toString();
    }

    private synchronized void stop() {
        endpointDispatcher.clear();
        runtimeView.ready(false);
        operationalModules.stop();
        plugins.stop();
    }
}
