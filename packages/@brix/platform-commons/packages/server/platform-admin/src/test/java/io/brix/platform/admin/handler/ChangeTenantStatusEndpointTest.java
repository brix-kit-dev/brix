/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import static io.brix.platform.admin.TestEndpointCalls.NO_TRACE;
import static io.brix.platform.admin.TestEndpointCalls.bodyOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import io.brix.platform.admin.TestEndpointCalls;
import io.brix.platform.audit.internal.PlatformAuditAdministration;
import io.brix.platform.audit.internal.RecordPlatformAuditCommand;
import io.brix.platform.auth.api.PermissionCode;
import io.brix.platform.tenant.internal.ChangeTenantStatusCommand;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.brix.platform.tenant.internal.TenantAdministrationException.Code;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointRequestInvalidException;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.endpoint.TypedEndpointRules;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.operational.OperationalModuleDescriptorLoader;

/**
 * {@code PATCH /api/platform/tenants/{tenantId}/status} with the shipped descriptor and schema, through the dispatcher
 * (super-admin §6; multi-tenant §1.2, list 2, point 15). Who may call it is in
 * {@code PlatformAdminEndpointAuthorizationTest}.
 */
class ChangeTenantStatusEndpointTest {

    private static final long TENANT = 976369206184382464L;

    private final TenantAdministration tenants = mock(TenantAdministration.class);
    private final PlatformAuditAdministration audit = mock(PlatformAuditAdministration.class);
    private final OperationalContext context = mock(OperationalContext.class);
    private final OperationalModuleDescriptor.EndpointDeclaration endpoint = new OperationalModuleDescriptorLoader()
        .load(getClass().getClassLoader().getResource(OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE))
        .endpoints().get("platform.tenants.change-status.v1");

    @Test
    void theOwnerDoesItWithTheReasonAndThePlatformRecordsWhoAndWhich() {
        EndpointResponse disabled = call("DISABLED", " the contract ended ");
        EndpointResponse enabled = call("ACTIVE", "a new contract");

        assertEquals("204 null 204 null",
            disabled.status() + " " + disabled.body() + " " + enabled.status() + " " + enabled.body());
        verify(tenants).changeTenantStatus(new ChangeTenantStatusCommand(TENANT, false, "the contract ended"));
        verify(tenants).changeTenantStatus(new ChangeTenantStatusCommand(TENANT, true, "a new contract"));
        assertEquals(List.of(
            "TENANT_STATUS_CHANGED 1001 TENANT " + TENANT + " [" + TENANT + "] true tenant-disabled null",
            "TENANT_STATUS_CHANGED 1001 TENANT " + TENANT + " [" + TENANT + "] true tenant-enabled null"), recorded());
    }

    @Test
    void whatTheOwnerRefusesIsRecordedAndAnsweredAsTheOwnerSaidIt() {
        doThrow(new TenantAdministrationException(Code.INSTALLATION_QUOTA_EXCEEDED)).when(tenants)
            .changeTenantStatus(any());

        assertEquals(Code.INSTALLATION_QUOTA_EXCEEDED,
            assertThrows(TenantAdministrationException.class, () -> call("ACTIVE", "a new contract")).code());

        assertEquals(List.of("TENANT_STATUS_CHANGED 1001 TENANT " + TENANT + " [" + TENANT
            + "] false tenant-enabled platform-tenant.installation_quota_exceeded"), recorded());
    }

    @Test
    void anotherStatusNeverReachesTheOwner() {
        for (String status : List.of("TRIAL", "ARCHIVED", "DELETED", "PENDING_ACTIVATION", "active", "")) {
            assertThrows(EndpointRequestInvalidException.class, () -> call(status, "the contract ended"), status);
        }
        assertThrows(EndpointRequestInvalidException.class, () -> call(Map.of("status", "DISABLED")));
        assertThrows(EndpointRequestInvalidException.class, () -> call(Map.of("reason", "the contract ended")));
        verifyNoInteractions(tenants, audit);
    }

    /** The reason is kept for good, and the tenant's owners may read it. */
    @ParameterizedTest(name = "[{index}]")
    @MethodSource("io.brix.platform.admin.handler.ResetAndRevokePlatformAdminEndpointTest#textsThatTheAuditMustNotHave")
    void aReasonThatTheAuditMustNotHaveNeverReachesTheOwner(String reason) {
        assertThrows(EndpointRequestInvalidException.class, () -> call("DISABLED", reason));
        verifyNoInteractions(tenants, audit);
    }

    /** Super-admin §6: a call that is repeated is answered as the first one was. */
    @Test
    void itIsReplayedThroughTheTenantOwner() {
        EndpointContract contract = endpoint.contract();
        assertEquals(TenantAdministration.CONTRACT_ID, contract.replay().writeContract());
        assertEquals(Optional.empty(),
            TypedEndpointRules.problem(handler(), contract, getClass().getClassLoader()));
    }

    private List<String> recorded() {
        ArgumentCaptor<RecordPlatformAuditCommand> written = ArgumentCaptor.forClass(RecordPlatformAuditCommand.class);
        verify(audit, atLeastOnce()).record(written.capture());
        return written.getAllValues().stream().map(record -> record.action() + " " + record.actorIdentityId() + " "
            + record.targetType() + " " + record.targetId() + " " + record.affectedTenants() + " " + record.success()
            + " " + record.reasonCode() + " " + record.errorCode()).toList();
    }

    private EndpointResponse call(String status, String reason) {
        return call(Map.of("status", status, "reason", reason));
    }

    private EndpointResponse call(Map<String, Object> request) {
        EndpointContract contract = endpoint.contract();
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher();
        dispatcher.replaceSnapshot(List.of(new EndpointRoute("platform-admin", endpoint.endpointId(), endpoint.method(),
            endpoint.path(), endpoint.accessPolicy(), handler(), new EndpointContract(contract.requestSchemaRef(),
                contract.responseSchemaRef(), contract.status(), contract.timeoutPolicyRef()))), TenantGrantTable.empty());
        return dispatcher.invoke(endpoint.method(), endpoint.path().replace("{tenantId}", String.valueOf(TENANT)),
            bodyOf(request), Map.of(),
            TestEndpointCalls.administrator(PermissionCode.PLATFORM_TENANT_UPDATE_STATUS), NO_TRACE);
    }

    private ChangeTenantStatusHandler handler() {
        when(context.requireInternalContract(TenantAdministration.class)).thenReturn(tenants);
        when(context.requireInternalContract(PlatformAuditAdministration.class)).thenReturn(audit);
        return new ChangeTenantStatusHandler(context);
    }
}
