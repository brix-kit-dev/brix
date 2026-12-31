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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;

import io.brix.platform.admin.TestEndpointCalls;
import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.audit.internal.PlatformAuditAdministration;
import io.brix.platform.audit.internal.RecordPlatformAuditCommand;
import io.brix.platform.auth.api.PermissionCode;
import io.brix.platform.identity.internal.CreatePlatformAdminCommand;
import io.brix.platform.identity.internal.PlatformAdminCreationView;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.PlatformIdentityAdministrationException;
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
 * {@code POST /api/platform/admins} with the shipped descriptor and schemas, through the dispatcher (super-admin §6,
 * §15.4; identity-auth M1 slice 4, point 22). Who may call it is in {@code PlatformAdminEndpointAuthorizationTest}.
 */
class CreatePlatformAdminEndpointTest {

    private static final Map<String, Object> NEWCOMER =
        Map.of("username", "newcomer", "email", "new@example.invalid", "notes", "looks after the hospital");

    private final PlatformIdentityAdministration identities = mock(PlatformIdentityAdministration.class);
    private final PlatformAuditAdministration audit = mock(PlatformAuditAdministration.class);
    private final OperationalContext context = mock(OperationalContext.class);

    @Test
    void theNewAdministratorIsAnsweredWithoutTheLinkAndRecorded() {
        when(identities.createAdministrator(any()))
            .thenReturn(new PlatformAdminCreationView(976369206184382464L, 974180454301175808L, true));

        EndpointResponse answer = create(NEWCOMER);

        assertEquals(200, answer.status());
        JsonNode body = answer.body();
        assertEquals("976369206184382464", body.get("id").asString());
        assertEquals("974180454301175808", body.get("identityId").asString());
        assertEquals(true, body.get("setupLinkSent").asBoolean());
        assertEquals(3, body.size(), "only the ids and the delivery marker");
        verify(identities).createAdministrator(new CreatePlatformAdminCommand(1001L, "newcomer", "new@example.invalid",
            "looks after the hospital"));
        assertEquals("SUPER_ADMIN_CREATED 1001 PLATFORM_ADMIN 976369206184382464 [] true null", recorded());
    }

    /** The console of before asks for a role and a display name; there is one role, and nobody has another name. */
    @ParameterizedTest
    @MethodSource("requestsTheSchemaRefuses")
    void aRequestTheSchemaRefusesNeverReachesTheOwner(Map<String, Object> request) {
        assertThrows(EndpointRequestInvalidException.class, () -> create(request));

        verifyNoInteractions(identities, audit);
    }

    static Stream<Map<String, Object>> requestsTheSchemaRefuses() {
        return Stream.of(
            with("username", null),
            with("username", "   "),
            with("username", "x".repeat(129)),
            with("email", null),
            with("email", "not-an-email"),
            with("email", "new@example.invalid\r\nBcc: other@example.invalid"),
            // The mail library reads each of these as new@example.invalid; the owner would find no account with the text.
            with("email", "<new@example.invalid>"),
            with("email", "Newcomer<new@example.invalid>"),
            with("email", "new@example.invalid,"),
            with("email", ",new@example.invalid"),
            with("email", "new@example.invalid(work)"),
            // It sends no mail to these, or to somebody else.
            with("email", "new@example.invalid;"),
            with("email", "mailto:new@example.invalid"),
            with("email", "new.@example.invalid"),
            with("email", "new@example..invalid"),
            with("email", "new@example.invalid."),
            with("email", "n\u00e9w@example.invalid"),
            with("email", "n".repeat(255 - "@example.invalid".length()) + "@example.invalid"),
            with("notes", "n".repeat(1001)),
            with("role", "PLATFORM_SUPER_ADMIN"),
            with("displayName", "The New One"),
            with("password", "secret"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"first.last+tag@sub.example.invalid", "O'Neil_1@Example.Invalid", "admin@localhost"})
    void anOrdinaryAddressReachesTheOwnerAsItWasTyped(String address) {
        when(identities.createAdministrator(any())).thenReturn(new PlatformAdminCreationView(2L, 3L, true));

        assertEquals(200, create(with("email", address)).status());

        verify(identities).createAdministrator(new CreatePlatformAdminCommand(1001L, "newcomer", address,
            "looks after the hospital"));
    }

    /** They are there and have their link: the same call with the same key says so once more, and writes the record. */
    @Test
    void whoWasAddedWithoutTheRecordIsAnsweredSo() {
        when(identities.createAdministrator(any())).thenReturn(new PlatformAdminCreationView(2L, 3L, true));
        when(audit.record(any())).thenThrow(new IllegalStateException("no audit for now"));

        PlatformAdminEndpointException unrecorded =
            assertThrows(PlatformAdminEndpointException.class, () -> create(NEWCOMER));

        assertEquals("platform-admin.audit_write_failed", unrecorded.errorCode().wireCode());
        verify(identities).createAdministrator(any());
    }

    @Test
    void whatTheOwnerRefusesIsRecordedAndAnsweredAsTheOwnerSaidIt() {
        when(identities.createAdministrator(any())).thenThrow(new PlatformIdentityAdministrationException(
            PlatformIdentityAdministrationException.Code.EMAIL_REGISTERED));

        PlatformIdentityAdministrationException refused =
            assertThrows(PlatformIdentityAdministrationException.class, () -> create(NEWCOMER));

        assertEquals(PlatformIdentityAdministrationException.Code.EMAIL_REGISTERED, refused.code());
        assertEquals("SUPER_ADMIN_CREATED 1001 PLATFORM_ADMIN null [] false platform-identity.email_registered",
            recorded());
    }

    @Test
    void theCreationIsReplayedThroughTheIdentityOwner() {
        // Super-admin §6: required. The record goes with the one write through the identity owner's contract, so a call
        // that is repeated adds nobody and sends no second mail.
        EndpointContract contract = endpoint().contract();

        assertEquals(PlatformIdentityAdministration.CONTRACT_ID, contract.replay().writeContract());
        assertEquals(200, contract.status());
        assertEquals(Optional.empty(), TypedEndpointRules.problem(handler(), contract, getClass().getClassLoader()));
    }

    /** The one record, without anything of the person: no name, no mail address, no link. */
    private String recorded() {
        ArgumentCaptor<RecordPlatformAuditCommand> written = ArgumentCaptor.forClass(RecordPlatformAuditCommand.class);
        verify(audit).record(written.capture());
        RecordPlatformAuditCommand record = written.getValue();
        assertEquals(PlatformAuditActions.SUPER_ADMIN_CREATED, record.action());
        assertEquals(-1, record.toString().indexOf("new"), "nothing of the newcomer: " + record);
        return record.action() + " " + record.actorIdentityId() + " " + record.targetType() + " " + record.targetId() + " "
            + record.affectedTenants() + " " + record.success() + " " + record.errorCode();
    }

    private static Map<String, Object> with(String member, String value) {
        Map<String, Object> request = new HashMap<>(NEWCOMER);
        request.put(member, value);
        request.values().removeIf(java.util.Objects::isNull);
        return request;
    }

    private EndpointResponse create(Map<String, Object> request) {
        OperationalModuleDescriptor.EndpointDeclaration endpoint = endpoint();
        EndpointContract contract = endpoint.contract();
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher();
        dispatcher.replaceSnapshot(List.of(new EndpointRoute("platform-admin", endpoint.endpointId(), endpoint.method(),
            endpoint.path(), endpoint.accessPolicy(), handler(), new EndpointContract(contract.requestSchemaRef(),
                contract.responseSchemaRef(), contract.status(), contract.timeoutPolicyRef()))),
            TenantGrantTable.empty());
        return dispatcher.invoke("POST", "/api/platform/admins", bodyOf(request), Map.of(),
            TestEndpointCalls.administrator(PermissionCode.PLATFORM_ADMIN_CREATE), NO_TRACE);
    }

    private CreatePlatformAdminHandler handler() {
        when(context.requireInternalContract(PlatformIdentityAdministration.class)).thenReturn(identities);
        when(context.requireInternalContract(PlatformAuditAdministration.class)).thenReturn(audit);
        return new CreatePlatformAdminHandler(context);
    }

    private OperationalModuleDescriptor.EndpointDeclaration endpoint() {
        return new OperationalModuleDescriptorLoader()
            .load(getClass().getClassLoader().getResource(OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE))
            .endpoints().get("platform.admins.create.v1");
    }
}
