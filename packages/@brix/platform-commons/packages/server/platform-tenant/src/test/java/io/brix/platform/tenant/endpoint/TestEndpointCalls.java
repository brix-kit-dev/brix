/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.function.Executable;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import io.brix.platform.tenant.PlatformTenantPlugin;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointAccessDeniedException;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointMetrics;
import io.runtime.orchestrator.endpoint.EndpointPolicies;
import io.runtime.orchestrator.endpoint.EndpointRequestBody;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.EndpointTracing;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.OwnerUnitOfWorkEndpointBoundary;
import io.runtime.orchestrator.plugin.ClasspathPluginRuntimeDescriptorResolver;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.sdk.plugin.EndpointHandler;

/**
 * What a test passes to a dispatcher's one way in: a body not read yet, as the runtime's controller passes it, and a
 * receiver for the call's trace id (convergence list point 45k-2b-2). A body reads as the runtime reads the JSON text a
 * client sends, with every decimal digit. And the dispatcher itself, with an endpoint as the manifest declares it.
 */
final class TestEndpointCalls {

    /** The body of a request that has none. */
    static final EndpointRequestBody NO_BODY = longest -> null;

    /** Takes the call's trace id and keeps nothing. */
    static final Consumer<String> NO_TRACE = traceId -> { };

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TestEndpointCalls() {
    }

    /**
     * Returns the body a client sends as a value's JSON text.
     *
     * @param value the value; {@code null} for a request without a body
     * @return the body, not read yet
     */
    static EndpointRequestBody bodyOf(Object value) {
        if (value == null) {
            return NO_BODY;
        }
        String text = JSON.writeValueAsString(value);
        return longest -> JSON.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(text);
    }

    /**
     * Returns the host's dispatcher, for handlers without a database of their own: nothing is traced, measured or
     * replayed.
     *
     * @return the dispatcher, without routes
     */
    static DefaultPluginEndpointDispatcher dispatcher() {
        return new DefaultPluginEndpointDispatcher(EndpointPolicies.Limits.defaults(Duration.ofSeconds(5)),
            new OwnerUnitOfWorkEndpointBoundary(OwnerPersistenceProvider.none()), JSON, EndpointTracing.NOOP,
            EndpointMetrics.NOOP, () -> null);
    }

    /**
     * The dispatcher with one of platform-tenant's endpoints as its descriptor declares it, and the grant table the
     * runtime builds from the descriptor's permissions: the access policy, the method, the path and the schemas are
     * the manifest's. The answer is not replayed here, which comes after the checks this class looks at.
     */
    static DefaultPluginEndpointDispatcher declared(String endpointId, EndpointHandler<?, ?> handler) {
        PluginRuntimeDescriptor descriptor = new ClasspathPluginRuntimeDescriptorResolver()
            .resolve(new PlatformTenantPlugin()).orElseThrow();
        PluginRuntimeDescriptor.EndpointDeclaration endpoint = descriptor.endpointDeclarations().get(endpointId);
        List<TenantGrantTable.PermissionDeclaration> permissions = descriptor.permissionDeclarations().stream()
            .map(permission -> new TenantGrantTable.PermissionDeclaration("platform-tenant", permission.id(),
                permission.grants()))
            .toList();
        List<TenantGrantTable.EndpointPolicyDeclaration> policies = descriptor.endpointDeclarations().values().stream()
            .map(declared -> new TenantGrantTable.EndpointPolicyDeclaration("platform-tenant", declared.id(),
                declared.accessPolicy()))
            .toList();
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        dispatcher.replaceSnapshot(List.of(new EndpointRoute("platform-tenant", endpoint.id(), endpoint.method(),
            endpoint.path(), endpoint.accessPolicy(), handler, new EndpointContract(
                endpoint.contract().requestSchemaRef(), endpoint.contract().responseSchemaRef(),
                endpoint.contract().status()))), TenantGrantTable.build(permissions, policies));
        return dispatcher;
    }

    static void assertRefused(String code, int status, Executable call) {
        EndpointAccessDeniedException refused = assertThrows(EndpointAccessDeniedException.class, call, code);
        assertEquals(code, refused.errorCode());
        assertEquals(status, refused.status());
    }

    static Map<String, List<String>> headers(Map<String, String> values) {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        values.forEach((name, value) -> headers.put(name, List.of(value)));
        return headers;
    }
}
