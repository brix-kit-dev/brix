/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The one shape of an endpoint handler, as the root freezes it (root §5.4; convergence list point 45u-4). */
class EndpointHandlerContractTest {

    @Test
    void aHandlerTakesTheInvocationAndCompletesWithTheAnswer() {
        assertEquals(List.of("public abstract java.util.concurrent.CompletionStage<O> "
                + "io.runtime.sdk.plugin.EndpointHandler.handle(io.runtime.sdk.plugin.EndpointInvocation<I>)"),
            Arrays.stream(EndpointHandler.class.getMethods()).map(Method::toGenericString).toList());
    }
}
