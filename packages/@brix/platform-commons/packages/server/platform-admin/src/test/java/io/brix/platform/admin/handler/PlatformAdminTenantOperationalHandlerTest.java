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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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

import io.brix.platform.admin.TestEndpointCalls;
import io.brix.platform.admin.dto.CreatePlatformTenantRequest;
import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.audit.internal.PlatformAuditAdministration;
import io.brix.platform.audit.internal.RecordPlatformAuditCommand;
import io.brix.platform.tenant.internal.CreateFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.CreatePendingTenantCommand;
import io.brix.platform.tenant.internal.FirstOwnerInvitationLookup;
import io.brix.platform.tenant.internal.FirstOwnerInvitationView;
import io.brix.platform.tenant.internal.ResendFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.RevokeFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.brix.platform.tenant.internal.TenantAdministrationTenant;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointIdempotencyRefusedException;
import io.runtime.orchestrator.endpoint.EndpointRequestInvalidException;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.endpoint.TypedEndpointRules;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.operational.OperationalModuleDescriptorLoader;
import io.runtime.orchestrator.operational.OperationalModuleIdentity;
import io.runtime.orchestrator.operational.RuntimeOperationalView;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

class PlatformAdminTenantOperationalHandlerTest {

    private static final String CREATE = "platform.tenants.create.v1";
    private static final String INVITE = "platform.tenants.first-owner-invitations.create.v1";
    private static final String RESEND = "platform.tenants.first-owner-invitations.resend.v1";
    private static final String REVOKE = "platform.tenants.first-owner-invitations.revoke.v1";
    private static final String CURRENT = "platform.tenants.first-owner-invitations.current.v1";

    private final TenantAdministration tenantAdministration = org.mockito.Mockito.mock(TenantAdministration.class);
    private final PlatformAuditAdministration audit = org.mockito.Mockito.mock(PlatformAuditAdministration.class);
    private final OperationalContext context = new TestOperationalContext(tenantAdministration, audit);

    @Test
    void createTenantDelegatesToTenantAdministrationWithoutOwnerDataAccess() {
        when(tenantAdministration.createPendingTenant(any())).thenReturn(
            new TenantAdministrationTenant(42L, "acme", "Acme", "PENDING_ACTIVATION"));
        CreatePlatformTenantHandler handler = new CreatePlatformTenantHandler(context);

        var response = handler.handle(invocation(
            new CreatePlatformTenantRequest("acme", "Acme"),
            Optional.of("1001"),
            Optional.empty())).toCompletableFuture().join();

        assertEquals(42L, response.tenantId());
        assertEquals("PENDING_ACTIVATION", response.status());
        ArgumentCaptor<CreatePendingTenantCommand> command =
            ArgumentCaptor.forClass(CreatePendingTenantCommand.class);
        verify(tenantAdministration).createPendingTenant(command.capture());
        assertEquals("acme", command.getValue().code());
        assertEquals(1001L, command.getValue().platformAdminIdentityId());
    }

    @Test
    void aNewTenantIsAnsweredAsItsSchemaSays() {
        // The real descriptor and schemas, through the dispatcher (idempotency design D78; standard-link plan point 10b-3).
        when(tenantAdministration.createPendingTenant(any())).thenReturn(
            new TenantAdministrationTenant(42L, "acme", "Acme", "PENDING_ACTIVATION"));

        EndpointResponse answer = create(Map.of("code", "acme", "name", "Acme"));

        assertEquals(200, answer.status());
        JsonNode body = answer.body();
        assertEquals("42", body.get("tenantId").asString());
        assertEquals("acme", body.get("code").asString());
        assertEquals("PENDING_ACTIVATION", body.get("status").asString());
    }

    @ParameterizedTest
    @MethodSource("requestsTheSchemaRefuses")
    void aRequestTheSchemaRefusesNeverReachesTheOwner(Map<String, Object> request) {
        assertThrows(EndpointRequestInvalidException.class, () -> create(request));

        verify(tenantAdministration, never()).createPendingTenant(any());
    }

    static Stream<Map<String, Object>> requestsTheSchemaRefuses() {
        return Stream.of(
            Map.of("code", "acme"),
            Map.of("name", "Acme"),
            Map.of("code", "a", "name", "Acme"),
            Map.of("code", "Acme", "name", "Acme"),
            Map.of("code", "acme_1", "name", "Acme"),
            Map.of("code", "acme", "name", "   "),
            Map.of("code", "acme", "name", "Acme", "ownerIdentityId", 7));
    }

    @Test
    void theTenantCreationIsReplayedThroughTheTenantOwner() {
        // Super-admin §6: required. The record goes with the one write through the tenant owner's contract.
        EndpointContract contract = endpoint(CREATE).contract();

        assertEquals("brix.internal.tenant.administration", contract.replay().writeContract());
        assertEquals(Optional.empty(), TypedEndpointRules.problem(new CreatePlatformTenantHandler(context),
            contract, getClass().getClassLoader()));
    }

    @Test
    void aFirstOwnerInvitationIsAnsweredAsItsSchemaSays() {
        // Standard-link plan point 10b-4: the real descriptor and schemas, through the dispatcher.
        when(tenantAdministration.createFirstOwnerInvitation(any())).thenReturn(new FirstOwnerInvitationView(
            7L, 42L, "owner@example.invalid", "PENDING", OffsetDateTime.parse("2026-07-28T12:00:00Z")));

        EndpointResponse answer = invite(Map.of("inviteeEmail", "owner@example.invalid"));

        assertEquals(200, answer.status());
        JsonNode body = answer.body();
        assertEquals("7", body.get("invitationId").asString());
        assertEquals("42", body.get("tenantId").asString());
        assertEquals("PENDING", body.get("status").asString());
    }

    @ParameterizedTest
    @MethodSource("invitationsTheSchemaRefuses")
    void anInvitationTheSchemaRefusesNeverReachesTheOwner(Map<String, Object> request) {
        assertThrows(EndpointRequestInvalidException.class, () -> invite(request));

        verify(tenantAdministration, never()).createFirstOwnerInvitation(any());
    }

    static Stream<Map<String, Object>> invitationsTheSchemaRefuses() {
        return Stream.of(
            Map.of(),
            Map.of("inviteeEmail", ""),
            Map.of("inviteeEmail", "not-an-address"),
            Map.of("inviteeEmail", "owner@example.invalid", "locale", 7),
            // The caller does not choose where the invitation's link leads.
            Map.of("inviteeEmail", "owner@example.invalid", "inviteBaseUrl", "https://evil.example.invalid/invite"));
    }

    @Test
    void theInvitationIsReplayedThroughTheTenantOwner() {
        EndpointContract contract = endpoint(INVITE).contract();

        assertEquals("brix.internal.tenant.administration", contract.replay().writeContract());
        assertEquals(Optional.empty(), TypedEndpointRules.problem(new CreateFirstOwnerInvitationHandler(context),
            contract, getClass().getClassLoader()));
    }

    @Test
    void aResentInvitationIsAnsweredAsItsSchemaSays() {
        // Standard-link plan point 10b-5: the real descriptor and schemas, through the dispatcher.
        when(tenantAdministration.resendFirstOwnerInvitation(any())).thenReturn(new FirstOwnerInvitationView(
            8L, 42L, "owner@example.invalid", "PENDING", OffsetDateTime.parse("2026-07-28T12:00:00Z")));

        EndpointResponse answer = resend(Map.of("locale", "en-US"));

        assertEquals(200, answer.status());
        JsonNode body = answer.body();
        assertEquals("8", body.get("invitationId").asString());
        assertEquals("42", body.get("tenantId").asString());
        assertEquals("PENDING", body.get("status").asString());
        ArgumentCaptor<ResendFirstOwnerInvitationCommand> command =
            ArgumentCaptor.forClass(ResendFirstOwnerInvitationCommand.class);
        verify(tenantAdministration).resendFirstOwnerInvitation(command.capture());
        assertEquals(42L, command.getValue().tenantId());
        assertEquals("en-US", command.getValue().locale());
    }

    @Test
    void aResendNeedsNoBody() {
        // The handler took a call without a body before it was typed, and the path alone still makes a whole request.
        when(tenantAdministration.resendFirstOwnerInvitation(any())).thenReturn(new FirstOwnerInvitationView(
            8L, 42L, "owner@example.invalid", "PENDING", OffsetDateTime.parse("2026-07-28T12:00:00Z")));

        EndpointResponse answer = resend(null);

        assertEquals(200, answer.status());
        ArgumentCaptor<ResendFirstOwnerInvitationCommand> command =
            ArgumentCaptor.forClass(ResendFirstOwnerInvitationCommand.class);
        verify(tenantAdministration).resendFirstOwnerInvitation(command.capture());
        assertEquals(42L, command.getValue().tenantId());
        assertNull(command.getValue().locale());
    }

    @ParameterizedTest
    @MethodSource("resendsTheSchemaRefuses")
    void aResendTheSchemaRefusesNeverReachesTheOwner(Map<String, Object> request) {
        assertThrows(EndpointRequestInvalidException.class, () -> resend(request));

        verify(tenantAdministration, never()).resendFirstOwnerInvitation(any());
    }

    static Stream<Map<String, Object>> resendsTheSchemaRefuses() {
        return Stream.of(
            Map.of("locale", 7),
            Map.of("locale", "x".repeat(36)),
            // The owner resends to the invitee it holds: the caller chooses neither the invitee nor the link.
            Map.of("inviteeEmail", "other@example.invalid"),
            Map.of("inviteBaseUrl", "https://evil.example.invalid/invite"));
    }

    @Test
    void theResendIsReplayedThroughTheTenantOwner() {
        EndpointContract contract = endpoint(RESEND).contract();

        assertEquals("brix.internal.tenant.administration", contract.replay().writeContract());
        assertEquals(Optional.empty(), TypedEndpointRules.problem(new ResendFirstOwnerInvitationHandler(context),
            contract, getClass().getClassLoader()));
    }

    @Test
    void aRevokeIsAnsweredWithNoContent() {
        // Standard-link plan point 10b-6, D94: the real descriptor and schema, through the dispatcher. A revoke has
        // nothing to answer with.
        EndpointResponse answer = revoke("7", Map.of());

        assertEquals(204, answer.status());
        assertNull(answer.body());
        ArgumentCaptor<RevokeFirstOwnerInvitationCommand> command =
            ArgumentCaptor.forClass(RevokeFirstOwnerInvitationCommand.class);
        verify(tenantAdministration).revokeFirstOwnerInvitation(command.capture());
        assertEquals(42L, command.getValue().tenantId());
        assertEquals(7L, command.getValue().invitationId());
        assertEquals("platform-identity:1001", command.getValue().platformOperatorRef());
    }

    @ParameterizedTest
    @MethodSource("revokesTheSchemaRefuses")
    void aRevokeTheSchemaRefusesNeverReachesTheOwner(String invitationId, Map<String, List<String>> query) {
        assertThrows(EndpointRequestInvalidException.class, () -> revoke(invitationId, query));

        verify(tenantAdministration, never()).revokeFirstOwnerInvitation(any());
    }

    static Stream<Arguments> revokesTheSchemaRefuses() {
        return Stream.of(
            Arguments.of("seven", Map.of()),
            Arguments.of("0", Map.of()),
            // The path names the invitation, and nothing else comes with it.
            Arguments.of("7", Map.of("inviteeEmail", List.of("other@example.invalid"))),
            Arguments.of("7", Map.of("reason", List.of("cleanup"))));
    }

    @Test
    void theRevokeIsReplayedThroughTheTenantOwner() {
        EndpointContract contract = endpoint(REVOKE).contract();

        assertEquals("brix.internal.tenant.administration", contract.replay().writeContract());
        assertEquals(204, contract.status());
        assertEquals(Optional.empty(), TypedEndpointRules.problem(new RevokeFirstOwnerInvitationHandler(context),
            contract, getClass().getClassLoader()));
    }

    @Test
    void theCurrentInvitationIsAnsweredAsItsSchemaSays() {
        // Standard-link queue item 39, 39h, D270: the real descriptor and schemas, through the dispatcher.
        when(tenantAdministration.latestFirstOwnerInvitation(any(FirstOwnerInvitationLookup.class))).thenReturn(
            Optional.of(new FirstOwnerInvitationView(
                7L, 42L, "owner@example.invalid", "PENDING", OffsetDateTime.parse("2026-07-28T12:00:00Z"))));

        EndpointResponse answer = current("42", Map.of());

        assertEquals(200, answer.status());
        JsonNode body = answer.body();
        assertEquals("7", body.get("invitationId").asString());
        assertEquals("42", body.get("tenantId").asString());
        assertEquals("PENDING", body.get("status").asString());
        ArgumentCaptor<FirstOwnerInvitationLookup> lookup = ArgumentCaptor.forClass(FirstOwnerInvitationLookup.class);
        verify(tenantAdministration).latestFirstOwnerInvitation(lookup.capture());
        assertEquals(42L, lookup.getValue().tenantId());
        // multi-tenant T-3: the look is recorded, without the address.
        assertLookAtInvitation("7", null);
    }

    @Test
    void aLookAtAnInvitationThatFailsIsRecordedAndAnswersItsOwnError() {
        IllegalStateException failure = new IllegalStateException("the owner does not answer");
        when(tenantAdministration.latestFirstOwnerInvitation(any(FirstOwnerInvitationLookup.class)))
            .thenThrow(failure);

        assertEquals(failure, assertThrows(IllegalStateException.class, () -> current("42", Map.of())));

        assertLookAtInvitation(null, "platform.operation_failed");
    }

    @Test
    void aLookAtAnInvitationThatCannotBeRecordedGivesNothingAway() {
        when(audit.record(any())).thenThrow(new IllegalStateException("platform audit unavailable"));
        when(tenantAdministration.latestFirstOwnerInvitation(any(FirstOwnerInvitationLookup.class)))
            .thenReturn(Optional.empty());

        PlatformAdminEndpointException refused =
            assertThrows(PlatformAdminEndpointException.class, () -> current("42", Map.of()));

        assertEquals("platform-admin.audit_write_failed", refused.errorCode().wireCode());
    }

    private void assertLookAtInvitation(String invitationId, String errorCode) {
        ArgumentCaptor<RecordPlatformAuditCommand> look = ArgumentCaptor.forClass(RecordPlatformAuditCommand.class);
        verify(audit).record(look.capture());
        assertEquals(new RecordPlatformAuditCommand("FIRST_OWNER_INVITATION_VIEWED", 1001L, "platform-admin",
            "INVITATION", invitationId, List.of(42L), errorCode == null, "platform-operation", errorCode,
            look.getValue().traceId(), null, null), look.getValue());
    }

    @Test
    void aTenantWithoutAnInvitationIsAnsweredWithNull() {
        // The response schema allows null: the legacy handler answered nothing, unchecked, where its schema said an
        // invitation (D270).
        when(tenantAdministration.latestFirstOwnerInvitation(any(FirstOwnerInvitationLookup.class)))
            .thenReturn(Optional.empty());

        EndpointResponse answer = current("42", Map.of());

        assertEquals(200, answer.status());
        assertTrue(answer.body().isNull());
        assertLookAtInvitation(null, null);
    }

    @ParameterizedTest
    @MethodSource("currentReadsTheSchemaRefuses")
    void aCurrentReadTheSchemaRefusesNeverReachesTheOwner(String tenantId, Map<String, List<String>> query) {
        // A tenant id that is no positive integer was a 500 (39h): the runtime now refuses it with 400
        // endpoint.invalid_request, as it does on the other invitation endpoints.
        assertThrows(EndpointRequestInvalidException.class, () -> current(tenantId, query));

        verify(tenantAdministration, never()).latestFirstOwnerInvitation(any(FirstOwnerInvitationLookup.class));
    }

    static Stream<Arguments> currentReadsTheSchemaRefuses() {
        return Stream.of(
            Arguments.of("abc", Map.of()),
            Arguments.of("0", Map.of()),
            Arguments.of("-1", Map.of()),
            Arguments.of("4.5", Map.of()),
            Arguments.of("99999999999999999999", Map.of()),
            // The path names the tenant, and nothing else comes with it.
            Arguments.of("42", Map.of("status", List.of("PENDING"))));
    }

    @Test
    void theCurrentInvitationIsATypedReadOfItsTwoSchemas() {
        EndpointContract contract = endpoint(CURRENT).contract();
        GetFirstOwnerInvitationStatusHandler handler = new GetFirstOwnerInvitationStatusHandler(context);

        assertEquals("brix://schemas/platform-admin/current-first-owner-invitation-request/1.0.0",
            contract.requestSchemaRef());
        assertEquals("brix://schemas/platform-admin/current-first-owner-invitation/1.0.0",
            contract.responseSchemaRef());
        assertEquals(200, contract.status());
        assertEquals(Optional.empty(), TypedEndpointRules.problem(handler, contract, getClass().getClassLoader()));
    }

    private EndpointResponse create(Map<String, Object> request) {
        return call(CREATE, new CreatePlatformTenantHandler(context), "/api/platform/tenants", request,
            "platform:tenant:create");
    }

    private EndpointResponse invite(Map<String, Object> request) {
        return call(INVITE, new CreateFirstOwnerInvitationHandler(context),
            "/api/platform/tenants/42/first-owner-invitations", request, "platform:tenant:first-owner-invite");
    }

    private EndpointResponse resend(Map<String, Object> request) {
        return call(RESEND, new ResendFirstOwnerInvitationHandler(context),
            "/api/platform/tenants/42/first-owner-invitations/resend", request, "platform:tenant:first-owner-invite");
    }

    private EndpointResponse revoke(String invitationId, Map<String, List<String>> query) {
        return call(REVOKE, new RevokeFirstOwnerInvitationHandler(context),
            "/api/platform/tenants/42/first-owner-invitations/" + invitationId, null, query,
            "platform:tenant:first-owner-invite");
    }

    private EndpointResponse current(String tenantId, Map<String, List<String>> query) {
        return call(CURRENT, new GetFirstOwnerInvitationStatusHandler(context),
            "/api/platform/tenants/" + tenantId + "/first-owner-invitations/current", null, query,
            "platform:tenant:first-owner-invite");
    }

    private EndpointResponse call(String endpointId, EndpointHandler<?, ?> handler, String path,
            Map<String, Object> request, String permission) {
        return call(endpointId, handler, path, request, Map.of(), permission);
    }

    private EndpointResponse call(String endpointId, EndpointHandler<?, ?> handler, String path,
            Map<String, Object> request, Map<String, List<String>> query, String permission) {
        OperationalModuleDescriptor.EndpointDeclaration endpoint = endpoint(endpointId);
        EndpointContract contract = endpoint.contract();
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher();
        dispatcher.replaceSnapshot(List.of(new EndpointRoute("platform-admin", endpoint.endpointId(), endpoint.method(),
            endpoint.path(), endpoint.accessPolicy(), handler,
            new EndpointContract(contract.requestSchemaRef(), contract.responseSchemaRef(), contract.status(),
                contract.timeoutPolicyRef()))), TenantGrantTable.empty());
        return dispatcher.invoke(endpoint.method(), path, bodyOf(request), query,
            TestEndpointCalls.administrator(permission), NO_TRACE);
    }

    private OperationalModuleDescriptor.EndpointDeclaration endpoint(String endpointId) {
        return new OperationalModuleDescriptorLoader()
            .load(getClass().getClassLoader().getResource(OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE))
            .endpoints().get(endpointId);
    }

    @Test
    void createTenantTreatsATenantContextAsAnInvariant() {
        // The runtime answers 403 endpoint.tenant_context_forbidden before the handler (standard-link queue item 39,
        // 39d, D263; PlatformAdminEndpointAuthorizationTest).
        CreatePlatformTenantHandler handler = new CreatePlatformTenantHandler(context);

        assertThrows(IllegalStateException.class, () -> handler.handle(invocation(
            new CreatePlatformTenantRequest("acme", "Acme"),
            Optional.of("1001"),
            Optional.of("tenant-a"))));
        org.mockito.Mockito.verifyNoInteractions(tenantAdministration);
    }

    @Test
    void createFirstOwnerInvitationNeverReturnsTokenOrUrl() {
        OffsetDateTime expiresAt = OffsetDateTime.parse("2026-07-28T12:00:00Z");
        when(tenantAdministration.createFirstOwnerInvitation(any())).thenReturn(
            new FirstOwnerInvitationView(7L, 42L, "owner@example.invalid", "PENDING", expiresAt));
        CreateFirstOwnerInvitationHandler handler = new CreateFirstOwnerInvitationHandler(context);

        var response = handler.handle(invocation(
            new CreateFirstOwnerInvitationRequest(42L, "owner@example.invalid", "en-US"),
            Optional.of("1001"),
            Optional.empty())).toCompletableFuture().join();

        assertEquals(7L, response.invitationId());
        assertEquals("owner@example.invalid", response.inviteeEmail());
        ArgumentCaptor<CreateFirstOwnerInvitationCommand> command =
            ArgumentCaptor.forClass(CreateFirstOwnerInvitationCommand.class);
        verify(tenantAdministration).createFirstOwnerInvitation(command.capture());
        assertEquals(42L, command.getValue().tenantId());
        assertEquals("platform-identity:1001", command.getValue().platformOperatorRef());
        assertEquals("en-US", command.getValue().locale());
    }

    @Test
    void createFirstOwnerInvitationLetsTheOwnersConfigurationFailureThroughAsUnavailable() {
        TenantAdministrationException refused = new TenantAdministrationException(
            TenantAdministrationException.Code.FIRST_OWNER_INVITE_BASE_URL_NOT_CONFIGURED);
        when(tenantAdministration.createFirstOwnerInvitation(any())).thenThrow(refused);
        CreateFirstOwnerInvitationHandler handler = new CreateFirstOwnerInvitationHandler(context);

        TenantAdministrationException failure = assertThrows(
            TenantAdministrationException.class,
            () -> handler.handle(invocation(
                new CreateFirstOwnerInvitationRequest(42L, "owner@example.invalid", "en-US"),
                Optional.of("1001"),
                Optional.empty())));

        assertSame(refused, failure);
        assertEquals("platform-tenant.first_owner_invite_base_url_not_configured", failure.errorCode().wireCode());
        assertEquals(ErrorCategory.UNAVAILABLE, failure.errorCode().category());
    }

    @Test
    void createFirstOwnerInvitationLetsTheInviteeSetupConfigurationFailureThroughAsUnavailable() {
        TenantAdministrationException refused = new TenantAdministrationException(
            TenantAdministrationException.Code.FIRST_OWNER_SETUP_BASE_URL_NOT_CONFIGURED);
        when(tenantAdministration.createFirstOwnerInvitation(any())).thenThrow(refused);
        CreateFirstOwnerInvitationHandler handler = new CreateFirstOwnerInvitationHandler(context);

        TenantAdministrationException failure = assertThrows(
            TenantAdministrationException.class,
            () -> handler.handle(invocation(
                new CreateFirstOwnerInvitationRequest(42L, "owner@example.invalid", "en-US"),
                Optional.of("1001"),
                Optional.empty())));

        assertSame(refused, failure);
        assertEquals("platform-tenant.first_owner_setup_base_url_not_configured", failure.errorCode().wireCode());
        assertEquals(ErrorCategory.UNAVAILABLE, failure.errorCode().category());
    }

    @Test
    void createFirstOwnerInvitationLetsTheInviteeEligibilityFailureThroughAsAConflict() {
        TenantAdministrationException refused = new TenantAdministrationException(
            TenantAdministrationException.Code.FIRST_OWNER_INVITEE_IDENTITY_NOT_ELIGIBLE);
        when(tenantAdministration.createFirstOwnerInvitation(any())).thenThrow(refused);
        CreateFirstOwnerInvitationHandler handler = new CreateFirstOwnerInvitationHandler(context);

        TenantAdministrationException failure = assertThrows(
            TenantAdministrationException.class,
            () -> handler.handle(invocation(
                new CreateFirstOwnerInvitationRequest(42L, "owner@example.invalid", "en-US"),
                Optional.of("1001"),
                Optional.empty())));

        assertSame(refused, failure);
        assertEquals("platform-tenant.first_owner_invitee_identity_not_eligible", failure.errorCode().wireCode());
        assertEquals(ErrorCategory.CONFLICT, failure.errorCode().category());
    }

    @Test
    void createFirstOwnerInvitationLetsTheMissingTenantThroughAsNotFound() {
        TenantAdministrationException refused = new TenantAdministrationException(
            TenantAdministrationException.Code.TENANT_NOT_FOUND);
        when(tenantAdministration.createFirstOwnerInvitation(any())).thenThrow(refused);
        CreateFirstOwnerInvitationHandler handler = new CreateFirstOwnerInvitationHandler(context);

        TenantAdministrationException failure = assertThrows(
            TenantAdministrationException.class,
            () -> handler.handle(invocation(
                new CreateFirstOwnerInvitationRequest(42L, "owner@example.invalid", "en-US"),
                Optional.of("1001"),
                Optional.empty())));

        assertSame(refused, failure);
        assertEquals("platform-tenant.tenant_not_found", failure.errorCode().wireCode());
        assertEquals(ErrorCategory.NOT_FOUND, failure.errorCode().category());
    }

    @Test
    void resendFirstOwnerInvitationDelegatesToTenantOwner() {
        OffsetDateTime expiresAt = OffsetDateTime.parse("2026-07-28T12:00:00Z");
        when(tenantAdministration.resendFirstOwnerInvitation(any())).thenReturn(
            new FirstOwnerInvitationView(8L, 42L, "owner@example.invalid", "PENDING", expiresAt));
        ResendFirstOwnerInvitationHandler handler = new ResendFirstOwnerInvitationHandler(context);

        handler.handle(invocation(
            new ResendFirstOwnerInvitationRequest(42L, "en-US"),
            Optional.of("1001"),
            Optional.empty()));

        ArgumentCaptor<ResendFirstOwnerInvitationCommand> command =
            ArgumentCaptor.forClass(ResendFirstOwnerInvitationCommand.class);
        verify(tenantAdministration).resendFirstOwnerInvitation(command.capture());
        assertEquals(42L, command.getValue().tenantId());
        assertEquals("platform-identity:1001", command.getValue().platformOperatorRef());
        assertEquals("en-US", command.getValue().locale());
    }

    @Test
    void resendFirstOwnerInvitationLetsTheOwnersFailureThrough() {
        TenantAdministrationException refused = new TenantAdministrationException(
            TenantAdministrationException.Code.FIRST_OWNER_INVITATION_MISSING);
        when(tenantAdministration.resendFirstOwnerInvitation(any())).thenThrow(refused);
        ResendFirstOwnerInvitationHandler handler = new ResendFirstOwnerInvitationHandler(context);

        TenantAdministrationException failure = assertThrows(
            TenantAdministrationException.class,
            () -> handler.handle(invocation(
                new ResendFirstOwnerInvitationRequest(42L, "en-US"),
                Optional.of("1001"),
                Optional.empty())));

        assertSame(refused, failure);
        assertEquals("platform-tenant.first_owner_invitation_missing", failure.errorCode().wireCode());
        assertEquals(ErrorCategory.NOT_FOUND, failure.errorCode().category());
    }

    @Test
    void revokeFirstOwnerInvitationDelegatesToTenantOwner() {
        RevokeFirstOwnerInvitationHandler handler = new RevokeFirstOwnerInvitationHandler(context);

        Void response = handler.handle(invocation(
            new RevokeFirstOwnerInvitationRequest(42L, 7L),
            Optional.of("1001"),
            Optional.empty())).toCompletableFuture().join();

        assertNull(response);
        ArgumentCaptor<RevokeFirstOwnerInvitationCommand> command =
            ArgumentCaptor.forClass(RevokeFirstOwnerInvitationCommand.class);
        verify(tenantAdministration).revokeFirstOwnerInvitation(command.capture());
        assertEquals(42L, command.getValue().tenantId());
        assertEquals(7L, command.getValue().invitationId());
        assertEquals("platform-identity:1001", command.getValue().platformOperatorRef());
    }

    @Test
    void revokeFirstOwnerInvitationLetsTheOwnersFailureThrough() {
        TenantAdministrationException refused = new TenantAdministrationException(
            TenantAdministrationException.Code.FIRST_OWNER_INVITATION_NOT_REVOKABLE);
        doThrow(refused).when(tenantAdministration).revokeFirstOwnerInvitation(any());
        RevokeFirstOwnerInvitationHandler handler = new RevokeFirstOwnerInvitationHandler(context);

        TenantAdministrationException failure = assertThrows(
            TenantAdministrationException.class,
            () -> handler.handle(invocation(
                new RevokeFirstOwnerInvitationRequest(42L, 7L),
                Optional.of("1001"),
                Optional.empty())));

        assertSame(refused, failure);
        assertEquals("platform-tenant.first_owner_invitation_not_revokable", failure.errorCode().wireCode());
        assertEquals(ErrorCategory.CONFLICT, failure.errorCode().category());
    }

    @Test
    void aCreatedTenantIsWrittenToThePlatformAuditAfterTheOwnerCommitted() {
        when(tenantAdministration.createPendingTenant(any())).thenReturn(
            new TenantAdministrationTenant(42L, "acme", "Acme", "PENDING_ACTIVATION"));

        new CreatePlatformTenantHandler(context).handle(invocation(
            new CreatePlatformTenantRequest("acme", "Acme"), Optional.of("1001"), Optional.empty()));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(tenantAdministration, audit);
        order.verify(tenantAdministration).createPendingTenant(any());
        RecordPlatformAuditCommand record = recorded(order);
        assertEquals(PlatformAuditActions.TENANT_CREATED, record.action());
        assertEquals(1001L, record.actorIdentityId());
        assertEquals("platform-admin", record.executionIdentity());
        assertEquals("TENANT", record.targetType());
        assertEquals("42", record.targetId());
        assertEquals(java.util.List.of(42L), record.affectedTenants());
        assertEquals(true, record.success());
        assertEquals("platform-operation", record.reasonCode());
        assertEquals(null, record.errorCode());
        assertEquals(TestInvocations.TRACE_ID, record.traceId());
    }

    @Test
    void aFailedInvitationIsRecordedAsAFailureAndItsOwnErrorIsReturned() {
        // Standard-link queue item 39, 39c, D263: the audit keeps the tenant's code, module included.
        when(tenantAdministration.createFirstOwnerInvitation(any())).thenThrow(
            new TenantAdministrationException(TenantAdministrationException.Code.TENANT_NOT_FOUND));

        TenantAdministrationException failure = assertThrows(TenantAdministrationException.class,
            () -> new CreateFirstOwnerInvitationHandler(context).handle(invocation(
                new CreateFirstOwnerInvitationRequest(42L, "owner@example.invalid", "en-US"),
                Optional.of("1001"), Optional.empty())));

        assertEquals("platform-tenant.tenant_not_found", failure.errorCode().wireCode());
        RecordPlatformAuditCommand record = recorded(org.mockito.Mockito.inOrder(audit));
        assertEquals(PlatformAuditActions.FIRST_OWNER_INVITATION_CREATED, record.action());
        assertEquals(false, record.success());
        assertEquals("platform-tenant.tenant_not_found", record.errorCode());
        assertEquals("INVITATION", record.targetType());
        assertEquals(null, record.targetId());
        assertEquals(java.util.List.of(42L), record.affectedTenants());
    }

    @Test
    void aRefusalOfTheRuntimesWriteContractIsRecordedWithItsCodeAndPassesThrough() {
        // A call that reaches the owner's write while another with its key runs: the runtime's write contract refuses it
        // inside the owner, and the refusal comes out through the handler unchanged (standard-link plan queue item 39,
        // 39b, D264). The audit reads its code from the BrixException.
        EndpointIdempotencyRefusedException running = new EndpointIdempotencyRefusedException(
            EndpointIdempotencyRefusedException.Code.IN_PROGRESS);
        when(tenantAdministration.createPendingTenant(any())).thenThrow(running);

        EndpointIdempotencyRefusedException failure = assertThrows(EndpointIdempotencyRefusedException.class,
            () -> new CreatePlatformTenantHandler(context).handle(invocation(
                new CreatePlatformTenantRequest("acme", "Acme"), Optional.of("1001"), Optional.empty())));

        assertEquals(running, failure);
        RecordPlatformAuditCommand record = recorded(org.mockito.Mockito.inOrder(audit));
        assertEquals(PlatformAuditActions.TENANT_CREATED, record.action());
        assertEquals(false, record.success());
        assertEquals("endpoint.idempotency_in_progress", record.errorCode());
    }

    @Test
    void whenTheRecordCannotBeWrittenTheRequestFailsButTheOwnersChangeStays() {
        when(tenantAdministration.createPendingTenant(any())).thenReturn(
            new TenantAdministrationTenant(42L, "acme", "Acme", "PENDING_ACTIVATION"));
        IllegalStateException unavailable = new IllegalStateException("platform audit unavailable");
        when(audit.record(any())).thenThrow(unavailable);

        // Standard-link queue item 39, 39d, D263: the code declares its category, which gives the 503 it had.
        PlatformAdminEndpointException failure = assertThrows(PlatformAdminEndpointException.class,
            () -> new CreatePlatformTenantHandler(context).handle(invocation(
                new CreatePlatformTenantRequest("acme", "Acme"), Optional.of("1001"), Optional.empty())));

        assertEquals("platform-admin.audit_write_failed", failure.errorCode().wireCode());
        assertEquals(ErrorCategory.UNAVAILABLE, failure.errorCode().category());
        assertEquals(unavailable, failure.getCause());
        verify(tenantAdministration).createPendingTenant(any());
    }

    @Test
    void whenAFailedOperationCannotBeRecordedItsOwnErrorIsStillReturned() {
        doThrow(new TenantAdministrationException(
                TenantAdministrationException.Code.FIRST_OWNER_INVITATION_NOT_REVOKABLE))
            .when(tenantAdministration).revokeFirstOwnerInvitation(any());
        IllegalStateException unavailable = new IllegalStateException("platform audit unavailable");
        when(audit.record(any())).thenThrow(unavailable);

        TenantAdministrationException failure = assertThrows(TenantAdministrationException.class,
            () -> new RevokeFirstOwnerInvitationHandler(context).handle(invocation(
                new RevokeFirstOwnerInvitationRequest(42L, 7L), Optional.of("1001"), Optional.empty())));

        assertEquals("platform-tenant.first_owner_invitation_not_revokable", failure.errorCode().wireCode());
        assertEquals(unavailable, failure.getSuppressed()[0]);
    }

    @Test
    void revokingAndResendingAreRecordedWithTheInvitation() {
        when(tenantAdministration.resendFirstOwnerInvitation(any())).thenReturn(
            new FirstOwnerInvitationView(9L, 42L, "owner@example.invalid", "PENDING", OffsetDateTime.now().plusDays(7)));

        new RevokeFirstOwnerInvitationHandler(context).handle(invocation(
            new RevokeFirstOwnerInvitationRequest(42L, 7L), Optional.of("1001"), Optional.empty()));
        new ResendFirstOwnerInvitationHandler(context).handle(invocation(
            new ResendFirstOwnerInvitationRequest(42L, "en-US"), Optional.of("1001"), Optional.empty()));

        ArgumentCaptor<RecordPlatformAuditCommand> records = ArgumentCaptor.forClass(RecordPlatformAuditCommand.class);
        verify(audit, org.mockito.Mockito.times(2)).record(records.capture());
        assertEquals(PlatformAuditActions.FIRST_OWNER_INVITATION_REVOKED, records.getAllValues().get(0).action());
        assertEquals("7", records.getAllValues().get(0).targetId());
        assertEquals(PlatformAuditActions.FIRST_OWNER_INVITATION_RESENT, records.getAllValues().get(1).action());
        assertEquals("9", records.getAllValues().get(1).targetId());
    }

    @Test
    void aRequestRefusedBeforeTheOperationIsNotRecorded() {
        assertThrows(IllegalStateException.class, () -> new CreatePlatformTenantHandler(context).handle(invocation(
            new CreatePlatformTenantRequest("acme", "Acme"), Optional.of("1001"), Optional.of("tenant-a"))));

        org.mockito.Mockito.verifyNoInteractions(audit);
    }

    private RecordPlatformAuditCommand recorded(org.mockito.InOrder order) {
        ArgumentCaptor<RecordPlatformAuditCommand> record = ArgumentCaptor.forClass(RecordPlatformAuditCommand.class);
        order.verify(audit).record(record.capture());
        return record.getValue();
    }

    private static <T> EndpointInvocation<T> invocation(
            T body,
            Optional<String> actorId,
            Optional<String> tenantId) {
        return TestInvocations.call(body, actorId, tenantId);
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })

    private record TestOperationalContext(TenantAdministration tenantAdministration, PlatformAuditAdministration audit)
            implements OperationalContext {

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
            if (contractType.equals(PlatformAuditAdministration.class)) {
                return contractType.cast(audit);
            }
            if (!contractType.equals(TenantAdministration.class)) {
                throw new IllegalArgumentException("Unexpected contract type " + contractType.getName());
            }
            return contractType.cast(tenantAdministration);
        }
    }
}
