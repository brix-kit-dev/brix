/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Builds endpoint access policies through the same declaration parser the
 * Runtime uses for manifests and operational descriptors, and the verified
 * callers they take.
 */
public final class TestEndpointAccessPolicies {

    private TestEndpointAccessPolicies() {
    }

    /**
     * Platform endpoint that requires every given permission.
     *
     * @param permissions required permission IDs
     * @return policy
     */
    public static EndpointAccessPolicy platform(String... permissions) {
        return EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "required", "policyRef", "platform-token"),
            all(permissions),
            Map.of("mode", "forbidden"));
    }

    /**
     * Tenant management endpoint that requires every given permission.
     *
     * @param permissions required permission IDs
     * @return policy
     */
    public static EndpointAccessPolicy tenantActor(String... permissions) {
        return EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "required", "policyRef", "tenant-actor"),
            all(permissions),
            Map.of("mode", "required", "sourcePolicyRef", "authenticated-tenant"));
    }

    /**
     * Endpoint that shows public data to everybody. A host serves it only when {@link ApprovedOpenEndpoints} lists it.
     *
     * @return policy
     */
    public static EndpointAccessPolicy anonymous() {
        return EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "anonymous", "policyRef", "approved-anonymous"),
            Map.of("resourcePolicyRef", "public-data"),
            Map.of("mode", "forbidden"));
    }

    private static Map<String, Object> all(String... permissions) {
        return Map.of("permissions", List.of(permissions), "decision", "all", "resourcePolicyRef", "granted-scope");
    }

    /**
     * What the protocol adapter forwards for a verified platform token.
     *
     * @param actorId the administrator
     * @param permissions permission IDs of the token
     * @return headers
     */
    public static Map<String, List<String>> platformCaller(String actorId, String... permissions) {
        return Map.of(
            "x-actor-id", List.of(actorId),
            "x-auth-token-role", List.of("platform-admin"),
            "x-auth-token-type", List.of("access"),
            "x-auth-token-scope", List.of("PLATFORM"),
            "x-auth-permission", List.of(permissions));
    }

    /**
     * What the protocol adapter forwards for a verified token of a tenant's owner, whose permissions come from
     * {@link #ownerGrants}.
     *
     * @param actorId the owner
     * @param tenantId its tenant
     * @return headers
     */
    public static Map<String, List<String>> tenantOwner(String actorId, String tenantId) {
        return Map.of(
            "x-actor-id", List.of(actorId),
            "x-tenant-id", List.of(tenantId),
            "x-auth-token-role", List.of("actor"),
            "x-auth-token-type", List.of("access"),
            "x-auth-token-scope", List.of("actor"),
            "x-auth-tenant-role-type", List.of("OWNER"),
            "x-auth-tenant-ref-id", List.of("1"));
    }

    /**
     * Grants that give a tenant's owner the given permissions on the tenant's data.
     *
     * @param permissions permission IDs
     * @return grant table
     */
    public static TenantGrantTable ownerGrants(String... permissions) {
        return TenantGrantTable.build(Stream.of(permissions)
            .map(permission -> new TenantGrantTable.PermissionDeclaration("test-plugin", permission,
                List.of(new TenantGrantTable.Grant("OWNER", "TENANT"))))
            .toList(), List.of());
    }
}
