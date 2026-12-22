/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/** What a plugin binds in {@code configure} (root BRX-RS-MANIFEST-011, MANIFEST-013; convergence list point 45u-1). */
class PluginBootstrapContextContractTest {

    @Test
    void configureBindsTheFactoryOfEveryEntryPointAndNothingElse() {
        // No handler is created before the plugin has a context to take its capabilities from.
        Method[] bindings = PluginBootstrapContext.class.getMethods();

        assertEquals(Set.of("bindEndpointHandlerFactory", "bindQueryHandlerFactory", "bindCommandHandlerFactory",
            "bindEventHandlerFactory", "bindTaskFactory"),
            Arrays.stream(bindings).map(Method::getName).collect(Collectors.toSet()));
        for (Method binding : bindings) {
            assertEquals(List.of(String.class, HandlerFactory.class), List.of(binding.getParameterTypes()));
            assertTrue(Modifier.isAbstract(binding.getModifiers()), binding.getName());
        }
    }
}
