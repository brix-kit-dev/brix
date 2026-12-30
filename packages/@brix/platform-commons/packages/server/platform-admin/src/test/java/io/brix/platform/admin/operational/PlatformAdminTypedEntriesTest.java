/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.operational;

import static io.brix.platform.admin.TestEndpointCalls.NO_TRACE;
import static io.brix.platform.admin.TestEndpointCalls.bodyOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import io.brix.platform.admin.TestEndpointCalls;
import io.brix.platform.audit.internal.PlatformAuditAdministration;
import io.brix.platform.audit.internal.PlatformAuditEntryView;
import io.brix.platform.audit.internal.PlatformAuditPage;
import io.brix.platform.audit.internal.PlatformAuditQuery;
import io.brix.platform.auth.api.PermissionCode;
import io.brix.platform.identity.internal.BootstrapStatusView;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.brix.platform.tenant.internal.InstallationQuotaView;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointRequestInvalidException;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.endpoint.TypedEndpointRules;
import io.runtime.orchestrator.operational.OperationalBootstrapContext;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.OperationalHandlerFactory;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.operational.OperationalModuleDescriptorLoader;
import io.runtime.orchestrator.operational.OperationalModuleIdentity;
import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.orchestrator.operational.RuntimeOperationalView;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.ManagedTask;

/**
 * Every endpoint of platform-admin meets the runtime's rules for a start: its handler names its request type, and the
 * request and response schemas its descriptor names are on the module's class path. The entries that used to read
 * their requests themselves are held to their schemas through the dispatcher: a request the schema refuses never
 * reaches the owner, and the answers are the ones the schemas describe (convergence list point 45k-1; root
 * BRX-RS-MANIFEST-017, MANIFEST-018, MANIFEST-022).
 */
class PlatformAdminTypedEntriesTest {

    private static final String STATUS = "platform.bootstrap.status.v1";
    private static final String QUOTA = "platform.license.quota.v1";
    private static final String AUDIT = "platform.audit-logs.list.v1";
    private static final Set<String> HELD_HERE = Set.of(STATUS, QUOTA, AUDIT);

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final PlatformBootstrapAdministration bootstrap = mock(PlatformBootstrapAdministration.class);
    private final TenantAdministration tenants = mock(TenantAdministration.class);
    private final PlatformAuditAdministration audit = mock(PlatformAuditAdministration.class);
    private final Map<Class<?>, Object> owners = Map.of(
        PlatformBootstrapAdministration.class, bootstrap,
        TenantAdministration.class, tenants,
        PlatformAuditAdministration.class, audit);

    private final OperationalModuleDescriptor descriptor = new OperationalModuleDescriptorLoader().load(
        getClass().getClassLoader().getResource(OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE));
    private final Map<String, OperationalHandlerFactory<? extends EndpointHandler<?, ?>>> factories =
        factories();
    private final DefaultPluginEndpointDispatcher dispatcher = dispatcher();

    @Test
    void everyEndpointMayStart() {
        List<String> problems = new ArrayList<>();
        for (OperationalModuleDescriptor.EndpointDeclaration endpoint : descriptor.endpoints().values()) {
            EndpointContract contract = endpoint.contract();
            TypedEndpointRules.problem(handler(endpoint), contract, getClass().getClassLoader())
                .ifPresent(problem -> problems.add(endpoint.endpointId() + " " + problem));
            for (String schemaRef : List.of(contract.requestSchemaRef(), contract.responseSchemaRef())) {
                String id = schemaId(schemaRef);
                if (!schemaRef.equals(id)) {
                    problems.add(endpoint.endpointId() + ": " + schemaRef
                        + (id == null ? " is not on the class path" : " is a file whose $id is " + id));
                }
            }
        }

        assertEquals(List.of(), problems);
        assertEquals(14, descriptor.endpoints().size(), "the endpoints this test was written for");
    }

    @Test
    void theBootstrapStatusTakesNoParameterAndIsAnsweredAsItsSchemaSays() {
        when(bootstrap.status()).thenReturn(
            new BootstrapStatusView(true, OffsetDateTime.parse("2026-12-21T06:00:30Z"), null));

        refused(STATUS, null, Map.of("open", List.of("false")), Map.of());
        JsonNode answer = answer(call(STATUS, null, Map.of(), Map.of()));

        assertTrue(answer.get("open").asBoolean());
        assertEquals("2026-12-21T06:00:30Z", answer.get("setupCodeExpiresAt").asString());
        assertFalse(answer.has("completedAt"), "a member without a value is not there");
        assertEquals(2, answer.size());
        verify(bootstrap, times(1)).status();
    }

    @Test
    void theQuotaTakesNoParameterAndIsAnsweredAsItsSchemaSays() {
        when(tenants.installationQuota()).thenReturn(new InstallationQuotaView("default", 3, 3, "OPEN_CORE_ACTIVE",
            null, false, "TENANT_QUOTA_EXCEEDED", OffsetDateTime.parse("2026-12-21T06:00:30Z")));
        Map<String, List<String>> caller = platformAdministrator(PermissionCode.PLATFORM_TENANT_READ);

        refused(QUOTA, null, Map.of("page", List.of("0")), caller);
        JsonNode answer = answer(call(QUOTA, null, Map.of(), caller));

        assertEquals("default", answer.get("installationId").asString());
        assertEquals(3, answer.get("quota").asInt());
        assertEquals(3, answer.get("used").asInt());
        assertFalse(answer.get("canCreateTenant").asBoolean());
        assertEquals("TENANT_QUOTA_EXCEEDED", answer.get("refusalReason").asString());
        assertFalse(answer.has("expiresAt"), "a member without a value is not there");
        assertEquals(7, answer.size());
        verify(tenants, times(1)).installationQuota();
    }

    @Test
    void theConsolesAuditQueryIsReadAsItsSchemaSaysAndAnythingElseIsRefused() {
        PlatformAuditEntryView refusedInvitation = new PlatformAuditEntryView(373732940393353217L,
            "FIRST_OWNER_INVITATION_CREATED", 1001L, "platform-admin", "INVITATION", null, List.of(42L), false,
            "platform-operation", "platform-tenant.tenant_not_found", "0af7651916cd43dd8448eb211c80319c", null, null,
            "platform-audit", Instant.parse("2026-10-28T07:22:30Z"));
        when(audit.query(any())).thenReturn(new PlatformAuditPage(List.of(refusedInvitation), 45, 2, 20));
        Map<String, List<String>> caller = platformAdministrator(PermissionCode.PLATFORM_AUDIT_READ);

        for (Map<String, List<String>> query : List.of(Map.of("tenantId", List.of("910001")),
                Map.of("result", List.of("MAYBE")), Map.of("size", List.of("0")), Map.of("page", List.of("-1")),
                Map.of("sort", List.of("action,asc")), Map.of("actorIdentityId", List.of("someone")),
                Map.of("actorIdentityId", List.of("0")), Map.of("action", List.of("A".repeat(65))),
                Map.of("page", List.of("1", "2")))) {
            refused(AUDIT, null, query, caller);
        }
        verifyNoMoreInteractions(audit);

        // What the console sends: the page, its size, newest first, and the filters that are set.
        JsonNode answer = answer(call(AUDIT, null, Map.of("page", List.of("2"), "size", List.of("20"),
            "sort", List.of("createdAt,desc"), "action", List.of("FIRST_OWNER_INVITATION_CREATED"),
            "result", List.of("FAILURE")), caller));

        verify(audit).query(new PlatformAuditQuery(2, 20, "FIRST_OWNER_INVITATION_CREATED", null, null, null, false));
        assertEquals(45, answer.get("totalElements").asLong());
        assertEquals(3, answer.get("totalPages").asInt());
        assertTrue(answer.get("last").asBoolean());
        JsonNode entry = answer.get("content").get(0);
        assertEquals("373732940393353217", entry.get("id").asString());
        assertEquals("FAILURE", entry.get("result").asString());
        assertEquals("42", entry.get("tenantId").asString());
        assertEquals("platform-tenant.tenant_not_found", entry.get("errorCode").asString());
        assertEquals("2026-10-28T07:22:30Z", entry.get("createdAt").asString());
        assertFalse(entry.has("actorUsername"), "the actor is shown by identity id only (D8)");
    }

    private EndpointResponse call(String endpointId, Object body, Map<String, List<String>> query,
            Map<String, List<String>> caller) {
        OperationalModuleDescriptor.EndpointDeclaration endpoint = descriptor.endpoints().get(endpointId);
        return dispatcher.invoke(endpoint.method(), endpoint.path(), bodyOf(body), query, caller, NO_TRACE);
    }

    private void refused(String endpointId, Object body, Map<String, List<String>> query,
            Map<String, List<String>> caller) {
        assertThrows(EndpointRequestInvalidException.class, () -> call(endpointId, body, query, caller),
            () -> endpointId + " with " + body + " and " + query);
    }

    /** The answer of a handler: the runtime has checked it against the response schema. */
    private static JsonNode answer(EndpointResponse response) {
        assertEquals(200, response.status());
        return response.body();
    }

    private static Map<String, List<String>> platformAdministrator(String permission) {
        return Map.of(
            "x-actor-id", List.of("1001"),
            "x-auth-token-role", List.of("platform-admin"),
            "x-auth-token-type", List.of("access"),
            "x-auth-token-scope", List.of("PLATFORM"),
            "x-auth-permission", List.of(permission));
    }

    /** The {@code $id} of the schema file a reference names, or {@code null} when the class path has none. */
    private String schemaId(String schemaRef) {
        String prefix = "brix://schemas/";
        if (schemaRef == null || !schemaRef.startsWith(prefix)) {
            return null;
        }
        String resource = "META-INF/brix/schemas/" + schemaRef.substring(prefix.length()) + ".json";
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            JsonNode id = in == null ? null : JSON.readTree(in).get("$id");
            return id == null ? null : id.asString();
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    private EndpointHandler<?, ?> handler(OperationalModuleDescriptor.EndpointDeclaration endpoint) {
        OperationalHandlerFactory<? extends EndpointHandler<?, ?>> factory = factories.get(endpoint.handlerId());
        assertTrue(factory != null, () -> endpoint.endpointId() + " has no handler bound to " + endpoint.handlerId());
        return factory.create(new Context());
    }

    private Map<String, OperationalHandlerFactory<? extends EndpointHandler<?, ?>>> factories() {
        Map<String, OperationalHandlerFactory<? extends EndpointHandler<?, ?>>> bound = new HashMap<>();
        new PlatformAdminOperationalModule().configure(new OperationalBootstrapContext() {
            @Override
            public void bindEndpointHandlerFactory(String handlerId,
                    OperationalHandlerFactory<? extends EndpointHandler<?, ?>> factory) {
                bound.put(handlerId, factory);
            }

            @Override
            public void bindTaskFactory(String handlerId, OperationalHandlerFactory<? extends ManagedTask> factory) {
            }
        });
        return bound;
    }

    private DefaultPluginEndpointDispatcher dispatcher() {
        List<EndpointRoute> routes = new ArrayList<>();
        for (String endpointId : HELD_HERE) {
            OperationalModuleDescriptor.EndpointDeclaration endpoint = descriptor.endpoints().get(endpointId);
            EndpointContract contract = endpoint.contract();
            routes.add(new EndpointRoute(descriptor.identity().moduleId(), endpointId, endpoint.method(),
                endpoint.path(), endpoint.accessPolicy(), handler(endpoint),
                new EndpointContract(contract.requestSchemaRef(), contract.responseSchemaRef(), contract.status(),
                    contract.timeoutPolicyRef())));
        }
        DefaultPluginEndpointDispatcher result = TestEndpointCalls.dispatcher();
        result.replaceSnapshot(routes, TenantGrantTable.empty());
        return result;
    }

    /** The owners this test plays, and a mock for any other contract a handler asks for. */
    private final class Context implements OperationalContext {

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

                @Override
                public RuntimeMessageView messages() {
                    return mock(RuntimeMessageView.class);
                }
            };
        }

        @Override
        public <C> C requireInternalContract(Class<C> contractType) {
            Object owner = owners.get(contractType);
            return contractType.cast(owner != null ? owner : mock(contractType));
        }
    }
}
