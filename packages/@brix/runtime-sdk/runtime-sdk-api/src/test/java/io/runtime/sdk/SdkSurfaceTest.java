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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.capability.registry.CapabilityLevel;
import io.runtime.sdk.plugin.BrixPlugin;

/**
 * The packages of the SDK and the types of its plugin SPI and of its capabilities. Every plugin sees them, and the
 * guard tells an api class by their names what it may use (root BRX-RS-LAYER-005, CAP-025), so one more is a decision
 * and not a side effect (convergence list points 45u-2 and 45v-1).
 */
class SdkSurfaceTest {

    @Test
    void theSdkHasThesePackages() throws Exception {
        assertEquals(List.of("annotation", "capability", "capability.registry", "command", "error", "event",
            "event.identity", "internalcontract", "page", "plugin", "query", "security"),
            List.copyOf(types().keySet()));
    }

    @Test
    void thePluginSpiAndTheAnnotationsAreTheseTypes() throws Exception {
        assertEquals(List.of("AccessDecision", "AccessScope", "BrixHealth", "BrixPlugin", "CallerIdentity",
            "CancellationSignal", "CommandHandler", "CommandInvocation", "EndpointHandler", "EndpointHandlingException",
            "EndpointInvocation", "EventHandler", "EventInvocation", "ExecutionIdentity",
            "HandlerFactory", "IdempotencyContext", "InvocationScope", "ManagedTask", "PluginBootstrapContext",
            "PluginContext", "PluginIdentity", "PluginLifecycleState", "PublisherDecision", "QueryHandler",
            "QueryInvocation", "TaskInvocation", "TraceContext"), types().get("plugin"));
        assertEquals(List.of("Since"), types().get("annotation"));
    }

    @Test
    void theCapabilityPackageHasTheseTypes() throws Exception {
        assertEquals(List.of("AuthCapability", "AuthContextCapability", "AuthFlowCapability", "AuthenticatedPrincipal",
            "BrixExternalHttpException", "CommandCapability", "CommandReceipt", "CommandSubmission",
            "CommandSubmitException", "ConfigNotFoundException", "ConfigStoreCapability", "DataScope",
            "DistributedLock", "EventBusCapability", "EventPublishException", "ExternalHttpCapability",
            "ExternalHttpRequest", "ExternalHttpResponse", "FileStorageCapability",
            "FirstOwnerInviteeIdentitySetupCapability", "IdGeneratorCapability", "IdentityAccountCapability",
            "JwtIssuerCapability", "LockCapability", "LogLevel", "NotificationCapability", "NotificationException",
            "NotificationRequest", "NotificationTemplateKeys", "ObservabilityCapability", "PasswordCapability",
            "PersistenceCapability", "PersistenceCapabilityException", "QueryCapability", "SecretEncryptionCapability",
            "SpanContext", "StateStoreCapability", "TenantAccessCapability", "TenantAwarePrincipal", "TenantTarget",
            "TotpCapability", "UnitOfWork"), types().get("capability"));
    }

    /** No level for an implementation that stands in for a capability the host does not have (45v-7). */
    @Test
    void aCapabilityHasOneOfTheseLevels() {
        assertEquals(List.of("CORE", "STANDARD", "EXTENDED", "EXPERIMENTAL"),
            Arrays.stream(CapabilityLevel.values()).map(Enum::name).toList());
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
