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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import io.brix.platform.admin.TestEndpointCalls;
import io.brix.platform.audit.internal.PlatformAuditAdministration;
import io.brix.platform.audit.internal.RecordPlatformAuditCommand;
import io.brix.platform.auth.api.PermissionCode;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.PlatformIdentityAdministrationException;
import io.brix.platform.identity.internal.PlatformIdentityAdministrationException.Code;
import io.brix.platform.identity.internal.ResetPlatformAdminCommand;
import io.brix.platform.identity.internal.RevokePlatformAdminCommand;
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
import io.runtime.sdk.plugin.EndpointHandler;

/**
 * {@code POST /api/platform/admins/{id}/reset-password} and {@code PATCH /api/platform/admins/{id}/revoke} with the
 * shipped descriptor and schemas, through the dispatcher (super-admin §6, §8.2; identity-auth M1 slice 4, point 23).
 * Who may call them is in {@code PlatformAdminEndpointAuthorizationTest}.
 */
class ResetAndRevokePlatformAdminEndpointTest {

    private static final long GRANT = 976369206184382464L;
    private static final String RESET = "platform.admins.reset-password.v1";
    private static final String REVOKE = "platform.admins.revoke.v1";
    private static final Map<String, Object> WHY = Map.of("reason", " lost the phone ");
    private static final Map<String, Object> WHY_AND_HOW =
        Map.of("reason", " lost the phone ", "confirmation", "met in person");

    private final PlatformIdentityAdministration identities = mock(PlatformIdentityAdministration.class);
    private final PlatformAuditAdministration audit = mock(PlatformAuditAdministration.class);
    private final OperationalContext context = mock(OperationalContext.class);
    private final Map<String, OperationalModuleDescriptor.EndpointDeclaration> endpoints =
        new OperationalModuleDescriptorLoader()
            .load(getClass().getClassLoader().getResource(OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE))
            .endpoints();

    /** The identity owner records what it did together with doing it, so nothing is recorded twice. */
    @Test
    void theOwnerGetsWhatWasAskedForAndNobodyElseRecordsIt() {
        EndpointResponse reset = call(RESET, WHY_AND_HOW);
        EndpointResponse revoked = call(REVOKE, WHY);

        assertEquals("204 null 204 null",
            reset.status() + " " + reset.body() + " " + revoked.status() + " " + revoked.body());
        verify(identities).resetAdministrator(
            new ResetPlatformAdminCommand(1001L, GRANT, "lost the phone", "met in person"));
        verify(identities).revokeAdministrator(new RevokePlatformAdminCommand(1001L, GRANT, "lost the phone"));
        verifyNoInteractions(audit);
    }

    @Test
    void whatTheOwnerRefusesIsRecordedAndAnsweredAsTheOwnerSaidIt() {
        doThrow(new PlatformIdentityAdministrationException(Code.OWN_ACCOUNT)).when(identities)
            .resetAdministrator(any());
        doThrow(new PlatformIdentityAdministrationException(Code.LAST_ADMINISTRATOR)).when(identities)
            .revokeAdministrator(any());

        assertEquals(Code.OWN_ACCOUNT, assertThrows(PlatformIdentityAdministrationException.class,
            () -> call(RESET, WHY_AND_HOW)).code());
        assertEquals(Code.LAST_ADMINISTRATOR, assertThrows(PlatformIdentityAdministrationException.class,
            () -> call(REVOKE, WHY)).code());

        ArgumentCaptor<RecordPlatformAuditCommand> written = ArgumentCaptor.forClass(RecordPlatformAuditCommand.class);
        verify(audit, times(2)).record(written.capture());
        assertEquals(List.of(
            "SUPER_ADMIN_PASSWORD_RESET 1001 PLATFORM_ADMIN " + GRANT + " false platform-identity.own_account",
            "SUPER_ADMIN_REVOKED 1001 PLATFORM_ADMIN " + GRANT + " false platform-identity.last_administrator"),
            written.getAllValues().stream().map(record -> record.action() + " " + record.actorIdentityId() + " "
                + record.targetType() + " " + record.targetId() + " " + record.success() + " " + record.errorCode())
                .toList());
        written.getAllValues().forEach(record -> {
            assertEquals("platform-operation", record.reasonCode());
            assertFalse(record.toString().contains("lost") || record.toString().contains("met in"),
                "what was not done needs no reason: " + record);
        });
    }

    /** Both texts go into the platform audit (super-admin BRX-SA-AUDIT-001). */
    @ParameterizedTest(name = "[{index}]")
    @MethodSource("textsThatTheAuditMustNotHave")
    void aTextThatTheAuditMustNotHaveNeverReachesTheOwner(String text) {
        assertThrows(EndpointRequestInvalidException.class, () -> call(REVOKE, Map.of("reason", text)));
        assertThrows(EndpointRequestInvalidException.class,
            () -> call(RESET, Map.of("reason", text, "confirmation", "met in person")));
        assertThrows(EndpointRequestInvalidException.class,
            () -> call(RESET, Map.of("reason", "lost the phone", "confirmation", text)));

        verifyNoInteractions(identities, audit);
    }

    static Stream<String> textsThatTheAuditMustNotHave() {
        return Stream.of("", " \u3000 ", "x".repeat(201), "two\nlines", "two\u2028lines", "hidden\u200Bspace",
            "turned\u202Earound", "asked new@example.invalid", "see https://id.example.test/#token=x");
    }

    /** The console of before asks for a reset without a reason, and nobody gives one a password here. */
    @Test
    void whoSaysTooLittleOrTooMuchNeverReachesTheOwner() {
        assertThrows(EndpointRequestInvalidException.class, () -> call(RESET, Map.of()));
        assertThrows(EndpointRequestInvalidException.class, () -> call(RESET, WHY));
        assertThrows(EndpointRequestInvalidException.class, () -> call(REVOKE, Map.of()));
        assertThrows(EndpointRequestInvalidException.class, () -> call(REVOKE, WHY_AND_HOW));
        assertThrows(EndpointRequestInvalidException.class, () -> call(RESET,
            Map.of("reason", "lost the phone", "confirmation", "met in person", "password", "secret")));

        call(REVOKE, Map.of("reason", "他把手机弄丢了（工单 4711）"));
        verify(identities).revokeAdministrator(any());
    }

    /** Super-admin §6: a call that is repeated ends or resets nobody twice, and sends no second mail. */
    @Test
    void bothAreReplayedThroughTheIdentityOwner() {
        for (String endpointId : List.of(RESET, REVOKE)) {
            EndpointContract contract = endpoints.get(endpointId).contract();
            assertEquals(PlatformIdentityAdministration.CONTRACT_ID, contract.replay().writeContract(), endpointId);
            assertEquals(204, contract.status(), endpointId);
            assertEquals(Optional.empty(),
                TypedEndpointRules.problem(handler(endpointId), contract, getClass().getClassLoader()), endpointId);
        }
    }

    private EndpointResponse call(String endpointId, Map<String, Object> request) {
        OperationalModuleDescriptor.EndpointDeclaration endpoint = endpoints.get(endpointId);
        EndpointContract contract = endpoint.contract();
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher();
        dispatcher.replaceSnapshot(List.of(new EndpointRoute("platform-admin", endpointId, endpoint.method(),
            endpoint.path(), endpoint.accessPolicy(), handler(endpointId), new EndpointContract(
                contract.requestSchemaRef(), contract.responseSchemaRef(), contract.status(),
                contract.timeoutPolicyRef()))), TenantGrantTable.empty());
        return dispatcher.invoke(endpoint.method(), endpoint.path().replace("{id}", String.valueOf(GRANT)),
            bodyOf(request), Map.of(), TestEndpointCalls.administrator(RESET.equals(endpointId)
                ? PermissionCode.PLATFORM_ADMIN_RESET_PASSWORD : PermissionCode.PLATFORM_ADMIN_REVOKE), NO_TRACE);
    }

    private EndpointHandler<?, ?> handler(String endpointId) {
        when(context.requireInternalContract(PlatformIdentityAdministration.class)).thenReturn(identities);
        when(context.requireInternalContract(PlatformAuditAdministration.class)).thenReturn(audit);
        return RESET.equals(endpointId) ? new ResetPlatformAdminHandler(context)
            : new RevokePlatformAdminHandler(context);
    }
}
