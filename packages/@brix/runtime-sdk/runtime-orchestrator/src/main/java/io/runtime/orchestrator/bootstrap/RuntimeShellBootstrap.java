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
package io.runtime.orchestrator.bootstrap;

import java.util.List;
import java.util.Objects;

import org.springframework.context.ConfigurableApplicationContext;

import io.runtime.orchestrator.plugin.PluginRuntimeState;
import io.runtime.orchestrator.operational.OperationalModuleRuntimeState;

/**
 * Host-facing Runtime Shell bootstrap API.
 *
 * <p>Host code uses this L2B API to start and stop the Runtime Shell plugin
 * chain. The API intentionally does not expose plugin implementations,
 * {@code CapabilityRegistry}, Spring container objects, or business types.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public final class RuntimeShellBootstrap {

    private final HostBootstrapCoordinator coordinator;
    /** Read by the shutdown hook, on a thread of its own. */
    private volatile RuntimeShellBootstrapHandle handle;

    /**
     * Creates the bootstrap API of a Host.
     *
     * @param coordinator Host bootstrap coordinator
     */
    public RuntimeShellBootstrap(HostBootstrapCoordinator coordinator) {
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator must not be null");
    }

    /**
     * Starts the Runtime Shell from a Spring Boot Host context.
     *
     * <p>This helper keeps Host entry points ultra-thin: Host code passes the
     * freshly created application context, while bootstrap lookup, failure
     * close, and exception propagation stay inside L2B Runtime. When the start
     * fails, whatever it fails with, the reason is in the log as one ERROR line,
     * the context is closed and the Host's {@link RuntimeShellFatalAction} ends
     * the process: a thread that a plugin left running does not keep it alive.
     * Where the action does not end it, as in an embedded Host, the failure is
     * thrown on.</p>
     *
     * @param applicationContext Spring application context
     * @return plugin runtime states after startup
     */
    public static RuntimeShellBootstrapHandle start(ConfigurableApplicationContext applicationContext) {
        Objects.requireNonNull(applicationContext, "applicationContext must not be null");
        RuntimeShellBootstrap bootstrap = null;
        try {
            bootstrap = applicationContext.getBean(RuntimeShellBootstrap.class);
            return bootstrap.start();
        } catch (Throwable e) {
            try {
                applicationContext.close();
            } catch (Throwable notClosed) {
                if (notClosed != e) {
                    e.addSuppressed(notClosed);
                }
            }
            if (bootstrap != null) {
                bootstrap.coordinator.endAfterFailedStart();
            }
            throw e;
        }
    }

    /**
     * Starts Runtime Shell plugin discovery and lifecycle orchestration.
     *
     * @return plugin runtime states after startup
     */
    public synchronized RuntimeShellBootstrapHandle start() {
        handle = coordinator.start();
        return handle;
    }

    /**
     * Stops the Runtime Shell plugin chain.
     */
    public void stop() {
        if (handle != null) {
            handle.shutdown();
        }
    }

    /**
     * Returns Runtime Shell readiness.
     *
     * @return true when every required plugin is ready
     */
    public boolean ready() {
        return handle != null ? handle.ready() : coordinator.ready();
    }

    /**
     * Returns runtime plugin states.
     *
     * @return immutable plugin states
     */
    public List<PluginRuntimeState> pluginStates() {
        return coordinator.pluginStates();
    }

    /**
     * Returns runtime operational module states.
     *
     * @return immutable operational states
     */
    public List<OperationalModuleRuntimeState> operationalStates() {
        return coordinator.operationalStates();
    }
}
