/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.plugin.BrixPlugin;

/**
 * The packages of the SDK and the types of its plugin SPI. Every plugin sees them, and the guard tells an api class by
 * their names what it may use (root BRX-RS-LAYER-005, CAP-025), so one more is a decision and not a side effect
 * (convergence list point 45u-2).
 */
class SdkSurfaceTest {

    @Test
    void theSdkHasThesePackages() throws Exception {
        assertEquals(List.of("annotation", "capability", "capability.registry", "command", "context", "error", "event",
            "event.identity", "host", "internalcontract", "page", "plugin", "query", "security", "support"),
            List.copyOf(types().keySet()));
    }

    @Test
    void thePluginSpiAndTheAnnotationsAreTheseTypes() throws Exception {
        assertEquals(List.of("AccessDecision", "AccessScope", "BrixHealth", "BrixPlugin", "CallerIdentity",
            "CancellationSignal", "CommandHandler", "CommandInvocation", "EndpointHandler", "EndpointHandlingException",
            "EndpointInvocation", "EndpointResponse", "EventHandler", "EventInvocation", "ExecutionIdentity",
            "HandlerFactory", "IdempotencyContext", "InvocationScope", "ManagedTask", "PluginBootstrapContext",
            "PluginContext", "PluginIdentity", "PluginLifecycleState", "PublisherDecision", "QueryHandler",
            "QueryInvocation", "TaskInvocation", "TraceContext", "TypedEndpointHandler"), types().get("plugin"));
        assertEquals(List.of("EventHandler", "Module", "Since"), types().get("annotation"));
    }

    /** The top-level types of the module's own classes, by package below {@code io.runtime.sdk}. */
    private static Map<String, List<String>> types() throws IOException, URISyntaxException {
        Path sdk = Path.of(BrixPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .resolve("io/runtime/sdk");
        try (Stream<Path> files = Files.walk(sdk)) {
            return files.map(sdk::relativize).map(Path::toString)
                .filter(name -> name.endsWith(".class") && !name.contains("$") && !name.endsWith("package-info.class"))
                .map(name -> name.substring(0, name.length() - ".class".length()).replace('/', '.'))
                .sorted()
                .collect(Collectors.groupingBy(name -> name.substring(0, name.lastIndexOf('.')), TreeMap::new,
                    Collectors.mapping(name -> name.substring(name.lastIndexOf('.') + 1), Collectors.toList())));
        }
    }
}
