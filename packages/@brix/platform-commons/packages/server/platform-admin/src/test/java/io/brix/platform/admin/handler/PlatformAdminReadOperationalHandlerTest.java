/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import static io.brix.platform.admin.TestEndpointCalls.NO_BODY;
import static io.brix.platform.admin.TestEndpointCalls.NO_TRACE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import tools.jackson.databind.JsonNode;

import io.brix.platform.identity.internal.PlatformAdminView;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.PlatformPageRequest;
import io.brix.platform.identity.internal.PlatformPageView;
import io.brix.platform.tenant.internal.InstallationQuotaView;
import io.brix.platform.tenant.internal.PlatformTenantView;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointRequestInvalidException;
import io.runtime.orchestrator.endpoint.EndpointResponseInvalidException;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.TypedEndpointRules;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.operational.OperationalModuleDescriptorLoader;
import io.runtime.orchestrator.operational.OperationalModuleIdentity;
import io.runtime.orchestrator.operational.RuntimeOperationalView;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.EndpointResponse;
import io.runtime.sdk.plugin.TypedEndpointHandler;

class PlatformAdminReadOperationalHandlerTest {

    private static final String TENANTS = "platform.tenants.list.v1";
    private static final String ADMINS = "platform.admins.list.v1";

    private final TenantAdministration tenantAdministration = org.mockito.Mockito.mock(TenantAdministration.class);
    private final PlatformIdentityAdministration identityAdministration =
            org.mockito.Mockito.mock(PlatformIdentityAdministration.class);
    private final OperationalContext context = new TestOperationalContext(
            tenantAdministration,
            identityAdministration);

    @Test
    void quotaReadDelegatesToTenantOwner() {
        OffsetDateTime updatedAt = OffsetDateTime.parse("2026-07-28T12:00:00Z");
        when(tenantAdministration.installationQuota()).thenReturn(new InstallationQuotaView(
            "default",
            3,
            1,
            "OPEN_CORE_ACTIVE",
            null,
            true,
            null,
            updatedAt));
        GetInstallationQuotaHandler handler = new GetInstallationQuotaHandler(context);

        var response = handler.handle(invocation(Map.of())).toCompletableFuture().join();

        assertEquals("default", response.installationId());
        assertEquals(3, response.quota());
        assertEquals(1, response.used());
        verify(tenantAdministration).installationQuota();
    }

    @Test
    void listTenantsTreatsATenantContextAsAnInvariant() {
        // The runtime answers 403 endpoint.tenant_context_forbidden before the handler (standard-link queue item 39,
        // 39d, D263; PlatformAdminEndpointAuthorizationTest): a call that still gets here is the platform's own error.
        ListPlatformTenantsHandler handler = new ListPlatformTenantsHandler(context);

        assertThrows(
            IllegalStateException.class,
            () -> handler.handle(new EndpointInvocation<>(
            null,
            Map.of(),
            Map.of(),
            Map.of(),
            Optional.of("tenant-a"),
            Optional.of("1001"),
            Optional.of("trace-1"),
            Instant.now().plusSeconds(30))));
        org.mockito.Mockito.verifyNoInteractions(tenantAdministration);
    }

    @Test
    void listAdminsTreatsAMissingOrUnreadablePlatformActorAsAnInvariant() {
        // The runtime answers 401 endpoint.authentication_required without a verified actor, and a platform token names
        // the administrator's identity id (standard-link queue item 39, 39d, D263).
        ListPlatformAdminsHandler handler = new ListPlatformAdminsHandler(context);

        for (Optional<String> actor : List.of(Optional.<String>empty(), Optional.of("not-an-id"), Optional.of("0"),
                Optional.of("-5"))) {
            assertThrows(
                IllegalStateException.class,
                () -> handler.handle(new EndpointInvocation<>(
                    null,
                    Map.of(),
                    Map.of(),
                    Map.of(),
                    Optional.empty(),
                    actor,
                    Optional.of("trace-1"),
                    Instant.now().plusSeconds(30))),
                actor.toString());
        }
        org.mockito.Mockito.verifyNoInteractions(identityAdministration);
    }

    @Test
    void theConsolesListQueriesAreAnsweredAsTheirSchemasSay() {
        // Standard-link queue item 39, 39i, D271: the real descriptor and schemas, through the dispatcher, which checks
        // the query before the handler and the answer against the page's schema after it; each list reads its owner's
        // contract, the tenant owner's and the identity owner's.
        OffsetDateTime createdAt = OffsetDateTime.parse("2026-07-28T12:00:00Z");
        when(tenantAdministration.listTenants(any())).thenReturn(tenantPage(new PlatformTenantView(
            42L, "acme", "Acme", "ACTIVE", createdAt, createdAt, 1, 3, "OPEN_CORE_ACTIVE", "zh-CN", "UTC", "LIGHT")));
        when(identityAdministration.listPlatformAdmins(any())).thenReturn(adminPage(new PlatformAdminView(
            10L, 100L, "admin", "admin@example.invalid", "PLATFORM_SUPER_ADMIN", "ACTIVE", true, null, createdAt)));

        EndpointResponse tenants = (EndpointResponse) tenants(Map.of(
            "page", List.of("0"),
            "size", List.of("20"),
            "sort", List.of("createdAt,desc"),
            "status", List.of("ACTIVE"),
            "q", List.of("acme")));
        EndpointResponse admins = (EndpointResponse) admins(Map.of(
            "page", List.of("0"),
            "size", List.of("20"),
            "sort", List.of("createdAt,desc")));

        assertEquals(200, tenants.status());
        assertEquals(1, ((JsonNode) tenants.body()).get("totalElements").asInt());
        JsonNode tenant = ((JsonNode) tenants.body()).get("content").get(0);
        assertEquals("42", tenant.get("tenantId").asString());
        assertEquals(3, tenant.get("quotaLimit").asInt());
        assertEquals("2026-07-28T12:00:00Z", tenant.get("createdAt").asString());
        assertEquals(200, admins.status());
        assertEquals(1, ((JsonNode) admins.body()).get("totalElements").asInt());
        JsonNode admin = ((JsonNode) admins.body()).get("content").get(0);
        assertEquals("10", admin.get("adminId").asString());
        assertEquals("admin@example.invalid", admin.get("email").asString());
        assertTrue(admin.get("notes").isNull());
        assertEquals(new io.brix.platform.tenant.internal.PlatformPageRequest(0, 20, "createdAt", true, "ACTIVE",
            "acme"), tenantRequests().get(0));
        assertEquals(new PlatformPageRequest(0, 20, "createdAt", true, null, null), adminRequests().get(0));
    }

    @ParameterizedTest
    @MethodSource("tenantQueriesTheSchemaAllows")
    void aTenantQueryTheSchemaAllowsReachesTheOwnerAsBefore(Map<String, List<String>> query,
            io.brix.platform.tenant.internal.PlatformPageRequest expected) {
        // The defaults, the size above 200 answered as 200 and a blank search that filters nothing are as they were.
        when(tenantAdministration.listTenants(any())).thenReturn(tenantPage());

        assertEquals(200, ((EndpointResponse) tenants(query)).status());
        assertEquals(List.of(expected), tenantRequests());
    }

    static Stream<Arguments> tenantQueriesTheSchemaAllows() {
        return Stream.of(
            Arguments.of(Map.of(), tenantRequest(0, 20, "createdAt", true, null, null)),
            Arguments.of(Map.of("size", List.of("1000")), tenantRequest(0, 200, "createdAt", true, null, null)),
            Arguments.of(Map.of("page", List.of("2147483647"), "size", List.of("1")),
                tenantRequest(2147483647, 1, "createdAt", true, null, null)),
            Arguments.of(Map.of("sort", List.of("name")), tenantRequest(0, 20, "name", true, null, null)),
            Arguments.of(Map.of("sort", List.of("code,ASC")), tenantRequest(0, 20, "code", false, null, null)),
            Arguments.of(Map.of("sort", List.of("tenantId,asc")), tenantRequest(0, 20, "tenantId", false, null, null)),
            Arguments.of(Map.of("status", List.of("TERMINATED")),
                tenantRequest(0, 20, "createdAt", true, "TERMINATED", null)),
            Arguments.of(Map.of("q", List.of("  ")), tenantRequest(0, 20, "createdAt", true, null, null)),
            Arguments.of(Map.of("q", List.of("x".repeat(256))),
                tenantRequest(0, 20, "createdAt", true, null, "x".repeat(256))));
    }

    @ParameterizedTest
    @MethodSource("adminQueriesTheSchemaAllows")
    void anAdministratorQueryTheSchemaAllowsReachesTheOwnerAsBefore(Map<String, List<String>> query,
            PlatformPageRequest expected) {
        when(identityAdministration.listPlatformAdmins(any())).thenReturn(adminPage());

        assertEquals(200, ((EndpointResponse) admins(query)).status());
        assertEquals(List.of(expected), adminRequests());
    }

    static Stream<Arguments> adminQueriesTheSchemaAllows() {
        return Stream.of(
            Arguments.of(Map.of(), new PlatformPageRequest(0, 20, "createdAt", true, null, null)),
            Arguments.of(Map.of("size", List.of("1000")),
                new PlatformPageRequest(0, 200, "createdAt", true, null, null)),
            Arguments.of(Map.of("sort", List.of("role,asc")),
                new PlatformPageRequest(0, 20, "role", false, null, null)),
            Arguments.of(Map.of("sort", List.of("identityId,DESC")),
                new PlatformPageRequest(0, 20, "identityId", true, null, null)),
            Arguments.of(Map.of("status", List.of("REVOKED")),
                new PlatformPageRequest(0, 20, "createdAt", true, "REVOKED", null)),
            Arguments.of(Map.of("q", List.of("admin")),
                new PlatformPageRequest(0, 20, "createdAt", true, null, "admin")));
    }

    @ParameterizedTest
    @MethodSource("listQueriesTheSchemasRefuse")
    void aListQueryItsSchemaRefusesNeverReachesTheOwner(String list, Map<String, List<String>> query) {
        // A page or size that was no integer and a status the owner did not know were 500 platform.unknown, the rest
        // went unnoticed (39i, D271): the runtime now refuses each with 400 endpoint.invalid_request. The owners
        // answer, so a query that got through would be answered.
        when(tenantAdministration.listTenants(any())).thenReturn(tenantPage());
        when(identityAdministration.listPlatformAdmins(any())).thenReturn(adminPage());

        assertThrows(EndpointRequestInvalidException.class, () -> list(list, query));
        org.mockito.Mockito.verify(tenantAdministration, org.mockito.Mockito.never()).listTenants(any());
        org.mockito.Mockito.verify(identityAdministration, org.mockito.Mockito.never()).listPlatformAdmins(any());
    }

    static Stream<Arguments> listQueriesTheSchemasRefuse() {
        String tooLong = "x".repeat(257);
        return Stream.of(
            Arguments.of("tenants", Map.of("page", List.of("abc"))),
            Arguments.of("tenants", Map.of("page", List.of("1.5"))),
            Arguments.of("tenants", Map.of("page", List.of("-1"))),
            Arguments.of("tenants", Map.of("page", List.of("2147483648"))),
            Arguments.of("tenants", Map.of("page", List.of(""))),
            Arguments.of("tenants", Map.of("page", List.of("1", "2"))),
            Arguments.of("tenants", Map.of("size", List.of("abc"))),
            Arguments.of("tenants", Map.of("size", List.of("0"))),
            Arguments.of("tenants", Map.of("size", List.of("-5"))),
            Arguments.of("tenants", Map.of("sort", List.of("foo"))),
            Arguments.of("tenants", Map.of("sort", List.of("foo,asc"))),
            Arguments.of("tenants", Map.of("sort", List.of("name,sideways"))),
            Arguments.of("tenants", Map.of("sort", List.of("name,Asc"))),
            Arguments.of("tenants", Map.of("sort", List.of(",asc"))),
            Arguments.of("tenants", Map.of("sort", List.of(""))),
            Arguments.of("tenants", Map.of("sort", List.of("role"))),
            Arguments.of("tenants", Map.of("status", List.of("FOO"))),
            Arguments.of("tenants", Map.of("status", List.of("active"))),
            Arguments.of("tenants", Map.of("status", List.of(""))),
            Arguments.of("tenants", Map.of("status", List.of("REVOKED"))),
            Arguments.of("tenants", Map.of("q", List.of(tooLong))),
            Arguments.of("tenants", Map.of("unknown", List.of("1"))),
            Arguments.of("admins", Map.of("page", List.of("abc"))),
            Arguments.of("admins", Map.of("size", List.of("abc"))),
            Arguments.of("admins", Map.of("size", List.of("0"))),
            Arguments.of("admins", Map.of("sort", List.of("code"))),
            Arguments.of("admins", Map.of("sort", List.of("foo"))),
            Arguments.of("admins", Map.of("status", List.of("FOO"))),
            Arguments.of("admins", Map.of("status", List.of("revoked"))),
            Arguments.of("admins", Map.of("status", List.of("PENDING_ACTIVATION"))),
            Arguments.of("admins", Map.of("q", List.of(tooLong))),
            Arguments.of("admins", Map.of("tenantId", List.of("1"))));
    }

    @Test
    void aListAnswerItsPageSchemaRefusesIsNeverSent() {
        // The runtime checks each answer against the page's schema (39i, D271): a tenant without a code and an
        // administrator without a role, which the owners never answer, are the platform's own error.
        when(tenantAdministration.listTenants(any())).thenReturn(tenantPage(new PlatformTenantView(
            42L, "", "Acme", "ACTIVE", null, null, null, null, null, null, null, null)));
        when(identityAdministration.listPlatformAdmins(any())).thenReturn(adminPage(new PlatformAdminView(
            10L, 100L, "admin", "admin@example.invalid", "", "ACTIVE", false, null, null)));

        assertThrows(EndpointResponseInvalidException.class, () -> tenants(Map.of()));
        assertThrows(EndpointResponseInvalidException.class, () -> admins(Map.of()));
    }

    @Test
    void theListsAreTypedReadsOfTheirSchemas() {
        Map<String, TypedEndpointHandler<?, ?>> handlers = Map.of(
            TENANTS, new ListPlatformTenantsHandler(context),
            ADMINS, new ListPlatformAdminsHandler(context));
        Map<String, List<String>> schemas = Map.of(
            TENANTS, List.of("platform-tenant-list-request", "platform-tenant-page"),
            ADMINS, List.of("platform-admin-list-request", "platform-admin-page"));

        for (Map.Entry<String, TypedEndpointHandler<?, ?>> list : handlers.entrySet()) {
            EndpointContract contract = endpoint(list.getKey()).contract();
            assertInstanceOf(TypedEndpointHandler.class, list.getValue());
            assertEquals("brix://schemas/platform-admin/" + schemas.get(list.getKey()).get(0) + "/1.0.0",
                contract.requestSchemaRef());
            assertEquals("brix://schemas/platform-admin/" + schemas.get(list.getKey()).get(1) + "/1.0.0",
                contract.responseSchemaRef());
            assertEquals(200, contract.status());
            // A typed endpoint starts only with both of its schemas on its class path.
            assertEquals(Optional.empty(),
                TypedEndpointRules.problem(list.getValue(), contract, getClass().getClassLoader()));
        }
    }

    private Object tenants(Map<String, List<String>> query) {
        return call(TENANTS, new ListPlatformTenantsHandler(context), "/api/platform/tenants", query,
            "platform:tenant:read");
    }

    private Object admins(Map<String, List<String>> query) {
        return call(ADMINS, new ListPlatformAdminsHandler(context), "/api/platform/admins", query,
            "platform:admin:read");
    }

    private Object list(String list, Map<String, List<String>> query) {
        return "tenants".equals(list) ? tenants(query) : admins(query);
    }

    private List<io.brix.platform.tenant.internal.PlatformPageRequest> tenantRequests() {
        ArgumentCaptor<io.brix.platform.tenant.internal.PlatformPageRequest> requests =
            ArgumentCaptor.forClass(io.brix.platform.tenant.internal.PlatformPageRequest.class);
        verify(tenantAdministration, org.mockito.Mockito.atLeastOnce()).listTenants(requests.capture());
        return requests.getAllValues();
    }

    private List<PlatformPageRequest> adminRequests() {
        ArgumentCaptor<PlatformPageRequest> requests = ArgumentCaptor.forClass(PlatformPageRequest.class);
        verify(identityAdministration, org.mockito.Mockito.atLeastOnce()).listPlatformAdmins(requests.capture());
        return requests.getAllValues();
    }

    private static io.brix.platform.tenant.internal.PlatformPageRequest tenantRequest(int page, int size,
            String sortBy, boolean descending, String status, String query) {
        return new io.brix.platform.tenant.internal.PlatformPageRequest(page, size, sortBy, descending, status, query);
    }

    private static io.brix.platform.tenant.internal.PlatformPageView<PlatformTenantView> tenantPage(
            PlatformTenantView... tenants) {
        return new io.brix.platform.tenant.internal.PlatformPageView<>(List.of(tenants), 0, 20, tenants.length, 1,
            true, true);
    }

    private static PlatformPageView<PlatformAdminView> adminPage(PlatformAdminView... admins) {
        return new PlatformPageView<>(List.of(admins), 0, 20, admins.length, 1, true, true);
    }

    private Object call(String endpointId, TypedEndpointHandler<?, ?> handler, String path,
            Map<String, List<String>> query, String permission) {
        OperationalModuleDescriptor.EndpointDeclaration endpoint = endpoint(endpointId);
        EndpointContract contract = endpoint.contract();
        DefaultPluginEndpointDispatcher dispatcher = new DefaultPluginEndpointDispatcher(Duration.ofSeconds(5));
        dispatcher.replaceSnapshot(List.of(new EndpointRoute("platform-admin", endpoint.endpointId(), endpoint.method(),
            endpoint.path(), endpoint.accessPolicy(), handler,
            new EndpointContract(contract.requestSchemaRef(), contract.responseSchemaRef(), contract.status(),
                contract.timeoutPolicyRef()))));
        return dispatcher.invoke(endpoint.method(), path, NO_BODY, query, Map.of(
            "x-actor-id", List.of("1001"),
            "x-auth-token-role", List.of("platform-admin"),
            "x-auth-token-type", List.of("access"),
            "x-auth-token-scope", List.of("PLATFORM"),
            "x-auth-permission", List.of(permission)), NO_TRACE);
    }

    private OperationalModuleDescriptor.EndpointDeclaration endpoint(String endpointId) {
        return new OperationalModuleDescriptorLoader()
            .load(getClass().getClassLoader().getResource(OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE))
            .endpoints().get(endpointId);
    }

    private static EndpointInvocation<Void> invocation(Map<String, List<String>> queryParameters) {
        return new EndpointInvocation<>(
            null,
            Map.of(),
            queryParameters,
            Map.of(),
            Optional.empty(),
            Optional.of("1001"),
            Optional.of("trace-1"),
            Instant.now().plusSeconds(30));
    }

    private record TestOperationalContext(
            TenantAdministration tenantAdministration,
            PlatformIdentityAdministration identityAdministration) implements OperationalContext {

        @Override
        public OperationalModuleIdentity moduleIdentity() {
            return new OperationalModuleIdentity("platform-admin", "3.2.0", "platform-commons");
        }

        @Override
        public RuntimeOperationalView runtimeView() {
            return new RuntimeOperationalView() {
                @Override
                public long entryGeneration() {
                    return 1L;
                }

                @Override
                public boolean ready() {
                    return true;
                }

                @Override
                public Set<String> requiredModuleIds() {
                    return Set.of("platform-admin");
                }
            };
        }

        @Override
        public <C> C requireInternalContract(Class<C> contractType) {
            if (contractType.equals(TenantAdministration.class)) {
                return contractType.cast(tenantAdministration);
            }
            if (contractType.equals(PlatformIdentityAdministration.class)) {
                return contractType.cast(identityAdministration);
            }
            throw new IllegalArgumentException("Unexpected contract type " + contractType.getName());
        }
    }
}
