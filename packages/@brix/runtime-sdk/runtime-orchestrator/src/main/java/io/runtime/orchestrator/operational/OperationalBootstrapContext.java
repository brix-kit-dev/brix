/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.operational;

import io.runtime.sdk.plugin.ManagedTask;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * Factory-only binding surface for a platform operational module.
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public interface OperationalBootstrapContext {

    /**
     * Binds a descriptor-declared endpoint handler factory. Its handler is typed, as every endpoint's is: the runtime
     * checks every request and response against the endpoint's schemas (convergence list point 45k-2a).
     *
     * @param handlerId descriptor handler identifier
     * @param factory handler factory
     */
    void bindEndpointHandlerFactory(
        String handlerId,
        OperationalHandlerFactory<? extends TypedEndpointHandler<?, ?>> factory);

    /**
     * Binds a descriptor-declared task factory.
     *
     * @param handlerId descriptor handler identifier
     * @param factory task factory
     */
    void bindTaskFactory(
        String handlerId,
        OperationalHandlerFactory<? extends ManagedTask> factory);
}
