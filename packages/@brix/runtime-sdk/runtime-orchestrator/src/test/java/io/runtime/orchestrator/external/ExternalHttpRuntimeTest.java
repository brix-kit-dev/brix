/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.external;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The host's external calls, as the runtime holds them. */
class ExternalHttpRuntimeTest {

    /**
     * The runtime's bean is no type of the SDK's API (convergence list point 45q-1). A plugin's code, which the build's
     * guard holds to that API, finds no type in it to take the bean by and call a service as any module it names; it
     * gets its own external calls from its {@code PluginContext}.
     */
    @Test
    void theRuntimeIsNoApiType() {
        assertEquals(List.of(), Arrays.stream(ExternalHttpRuntime.class.getInterfaces()).map(Class::getName).toList());
    }
}
