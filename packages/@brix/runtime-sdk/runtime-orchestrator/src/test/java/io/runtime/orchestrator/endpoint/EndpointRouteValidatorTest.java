/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.endpoint.EndpointAccessPolicy.AuthenticationMode;

class EndpointRouteValidatorTest {

    @Test
    void acceptsDeterministicCrossKindCandidateSet() {
        assertDoesNotThrow(() -> EndpointRouteValidator.validate(List.of(
            route("plugin-a", "plugin.read", "GET", "/api/plugins/{id}"),
            route("platform-admin", "platform.status", "GET", "/api/platform/status"))));
    }

    @Test
    void rejectsEquivalentTemplatesBeforeHandlersExist() {
        List<EndpointRouteDeclaration> declarations = List.of(
            route("plugin-a", "plugin.read", "GET", "/api/items/{id}"),
            route("platform-admin", "platform.read", "get", "/api/items/{name}/"));

        assertThrows(EndpointDispatchException.class, () -> EndpointRouteValidator.validate(declarations));
    }

    @Test
    void rejectsRoutesThatDifferOnlyInSlashesCaseOrEncoding() {
        // Root BRX-RS-MANIFEST-023: normalization-equivalent forms are one route.
        for (String path : List.of("/api//items/{id}", "/API/Items/{key}", "/api/%69tems/{id}")) {
            List<EndpointRouteDeclaration> declarations = List.of(
                route("plugin-a", "plugin.read", "GET", "/api/items/{id}"),
                route("plugin-b", "plugin.other", "GET", path));
            assertThrows(EndpointDispatchException.class, () -> EndpointRouteValidator.validate(declarations), path);
        }
    }

    @Test
    void acceptsOverlappingTemplatesWhereALiteralDecides() {
        // The app-tenant pair: GET /api/v1/tenants/by-code/members goes to by-code.
        assertDoesNotThrow(() -> EndpointRouteValidator.validate(List.of(
            route("app-tenant", "tenant.by-code", "GET", "/api/v1/tenants/by-code/{code}"),
            route("app-tenant", "tenant.members", "GET", "/api/v1/tenants/{tenantId}/members"))));
    }

    @Test
    void rejectsMalformedTemplates() {
        assertThrows(EndpointDispatchException.class, () -> EndpointRouteValidator.validate(List.of(
            route("plugin-a", "plugin.read", "GET", "/api/items/{id}.json"))));
    }

    @Test
    void rejectsTheIdentityProtocolSurfacesPrefixes() {
        // Root BRX-RS-SECURITY-011: neither plugins nor operational modules take these.
        for (String path : List.of("/oauth2/token", "/.well-known/jwks.json", "/Auth/login", "/bff/session")) {
            assertThrows(EndpointDispatchException.class, () -> EndpointRouteValidator.validate(List.of(
                route("plugin-a", "plugin.read", "GET", path))), path);
        }
    }

    @Test
    void rejectsPluginRoutesUnderTheOperationalNamespace() {
        // Root BRX-RS-LAYER-017: /api/platform/** belongs to platform operational modules.
        assertThrows(EndpointDispatchException.class, () -> EndpointRouteValidator.validatePluginRoutes(List.of(
            route("plugin-a", "plugin.read", "GET", "/api//Platform/admins"))));
        assertDoesNotThrow(() -> EndpointRouteValidator.validatePluginRoutes(List.of(
            route("plugin-a", "plugin.read", "GET", "/api/platform-tools/admins"))));
    }

    @Test
    void anEndpointWithoutAVerifiedCallerIsServedOnlyAsThePlatformApprovedIt() {
        // Root BRX-RS-SECURITY-001, S-1; standard-link plan D300. One is approved, written out: whether the platform
        // still waits for its first administrator (super-admin §6). A second one is a security decision.
        String status = "platform.bootstrap.status.v1";
        String path = "/api/platform/bootstrap/status";
        assertEquals(Set.of(
            new EndpointRouteDeclaration("platform-admin", status, "GET", path, AuthenticationMode.ANONYMOUS)),
            ApprovedOpenEndpoints.all());
        assertDoesNotThrow(() -> EndpointRouteValidator.validateOpenRoutes(ApprovedOpenEndpoints.all()));
        assertDoesNotThrow(() -> EndpointRouteValidator.validateOpenRoutes(List.of(
            route("plugin-a", "plugin.read", "GET", "/api/items"))));

        for (EndpointRouteDeclaration other : List.of(
                new EndpointRouteDeclaration("plugin-a", status, "GET", path, AuthenticationMode.ANONYMOUS),
                new EndpointRouteDeclaration("platform-admin", "platform.bootstrap.status.v2", "GET", path,
                    AuthenticationMode.ANONYMOUS),
                new EndpointRouteDeclaration("platform-admin", status, "POST", path, AuthenticationMode.ANONYMOUS),
                new EndpointRouteDeclaration("platform-admin", status, "GET", path + "/{installation}",
                    AuthenticationMode.ANONYMOUS))) {
            EndpointDispatchException refused = assertThrows(EndpointDispatchException.class,
                () -> EndpointRouteValidator.validateOpenRoutes(List.of(other)), other.toString());
            assertTrue(refused.getMessage().contains("authentication.mode=" + other.authentication().value()
                + ", but it is not on the platform's list"), refused.getMessage());
        }
    }

    private static EndpointRouteDeclaration route(String owner, String endpointId, String method, String path) {
        return new EndpointRouteDeclaration(owner, endpointId, method, path, AuthenticationMode.REQUIRED);
    }
}
