/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;

import io.brix.platform.identity.core.IdGenerator;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.entity.SetupToken;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.enums.PlatformAdminRole;
import io.brix.platform.identity.enums.PlatformAdminStatus;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException.Code;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.NotificationTemplateKeys;

class IdentityFirstOwnerInviteeSetupCapabilityImplTest {

    private static final String SETUP_BASE_URL = "https://tenant.example.invalid/setup";

    private final IdentityRepository identityRepository = mock(IdentityRepository.class);
    private final PlatformAdminRepository platformAdminRepository = mock(PlatformAdminRepository.class);
    private final SetupTokenRepository setupTokenRepository = mock(SetupTokenRepository.class);
    private final NotificationCapability notification = mock(NotificationCapability.class);
    private final IdGenerator idGenerator = mock(IdGenerator.class);
    private final RecordingUnitOfWork unitOfWork = new RecordingUnitOfWork();
    private final IdentityFirstOwnerInviteeSetupCapabilityImpl capability =
        new IdentityFirstOwnerInviteeSetupCapabilityImpl(
            identityRepository,
            platformAdminRepository,
            setupTokenRepository,
            Optional.of(notification),
            idGenerator,
            SETUP_BASE_URL,
            unitOfWork);

    @Test
    void setupForANewInviteeRunsInOneIdentityUnitOfWork() {
        when(identityRepository.findIdByEmail("owner@example.com")).thenReturn(Optional.empty());
        when(identityRepository.save(any(Identity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(platformAdminRepository.findByIdentityId(any())).thenReturn(Optional.empty());
        when(idGenerator.nextId()).thenReturn(10L, 11L);

        boolean sent = capability.sendSetupIfRequired(5L, "Owner@Example.com", "platform-identity:1", "en");

        assertTrue(sent);
        assertEquals(List.of("required"), unitOfWork.modes());
        verify(setupTokenRepository).markActiveTokensUsed(eq(10L), eq(SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP), any());
        ArgumentCaptor<NotificationRequest> request = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notification).send(request.capture());
        assertEquals(NotificationTemplateKeys.TENANT_OWNER_SETUP_INITIAL, request.getValue().templateKey());
        String setupUrl = request.getValue().variables().get("setupUrl");
        assertTrue(setupUrl.startsWith(SETUP_BASE_URL + "#token="), "the token rides in the fragment");
        assertTrue(!setupUrl.contains("?"), "no token in a query string (frontend FE-7)");
    }

    /**
     * A deployment that cannot send the link says what is missing. The link opens the hosted setup page, never a
     * /platform/** page (identity-auth BRX-IA-ONBOARD-002), and only its fragment carries the token.
     */
    @Test
    void aDeploymentThatCannotSendTheLinkSaysWhatIsMissing() {
        invitee(IdentityStatus.PENDING_SETUP);
        assertEquals(Code.NOTIFICATION_PROVIDER_MISSING, refusalToSend(Optional.empty(), SETUP_BASE_URL));
        for (String none : Arrays.asList(null, "", " ")) {
            assertEquals(Code.BASE_URL_NOT_CONFIGURED, refusalToSend(Optional.of(notification), none), "<" + none + ">");
        }
        for (String wrong : List.of("/auth/setup", "ftp://tenant.example.invalid/setup", "https:///setup",
                "https://tenant.example.invalid/setup?token=x", "https://tenant.example.invalid/setup#here",
                "https://tenant.example.invalid/platform/setup", "https://tenant.example.invalid/a setup")) {
            assertEquals(Code.BASE_URL_INVALID, refusalToSend(Optional.of(notification), wrong), wrong);
        }
        verify(notification, never()).send(any());
    }

    private Code refusalToSend(Optional<NotificationCapability> channel, String setupBaseUrl) {
        IdentityFirstOwnerInviteeSetupCapabilityImpl deployed = new IdentityFirstOwnerInviteeSetupCapabilityImpl(
            identityRepository, platformAdminRepository, setupTokenRepository, channel, idGenerator, setupBaseUrl, unitOfWork);
        return refusal(() -> deployed.sendSetupIfRequired(5L, "owner@example.com", "platform-identity:1", "en"));
    }

    @Test
    void nobodyHasTheId() {
        assertEquals(Code.IDENTITY_NOT_FOUND, refusal(() -> capability.requireIdentityEmail(10L)));
        assertEquals(Code.IDENTITY_NOT_FOUND, refusal(() -> capability.requireActiveIdentityEmail(10L)));
    }

    @Test
    void whoeverHasNotFinishedTheSetupGetsNoInvitationYet() {
        invitee(IdentityStatus.PENDING_SETUP);
        assertEquals(Code.INVITEE_NOT_SET_UP, refusal(() -> capability.requireActiveIdentityEmail(10L)));
    }

    /** Convergence list point 45x-13: an account locked as a whole is no active one. */
    @Test
    void anInviteeWhoseAccountIsLockedOrDisabledGetsNeitherASetupNorAnInvitation() {
        Identity identity = new Identity("owner@example.com", "owner@example.com");
        identity.setId(10L);
        when(identityRepository.findIdByEmail("owner@example.com")).thenReturn(Optional.of(10L));
        when(identityRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(identity));
        when(identityRepository.findById(10L)).thenReturn(Optional.of(identity));

        for (IdentityStatus status : List.of(IdentityStatus.LOCKED, IdentityStatus.DISABLED)) {
            identity.setStatus(status);
            var setup = assertThrows(IdentitySetupException.class,
                () -> capability.sendSetupIfRequired(5L, "owner@example.com", "platform-identity:1", "en"),
                status.name());
            assertEquals(Code.INVITEE_ACCOUNT_CLOSED, setup.code());
            var invitation = assertThrows(IdentitySetupException.class,
                () -> capability.requireActiveIdentityEmail(10L), status.name());
            assertEquals(Code.INVITEE_ACCOUNT_CLOSED, invitation.code());
        }
        verify(notification, never()).send(any());
    }

    /**
     * Super-admin BRX-SA-TENANT-002 and SA-8: whoever administers the platform is no tenant's member. That is the reason
     * also when the account is closed.
     */
    @Test
    void anAdministratorOfThePlatformIsNeitherInvitedNorAccepts() {
        Identity identity = invitee(IdentityStatus.ACTIVE);
        setStaffCredentials(identity);
        when(platformAdminRepository.findByIdentityId(10L)).thenReturn(Optional.of(admin(PlatformAdminStatus.ACTIVE)));

        for (IdentityStatus status : IdentityStatus.values()) {
            identity.setStatus(status);
            assertEquals(Code.INVITEE_ADMINISTERS_PLATFORM, refusal(
                () -> capability.sendSetupIfRequired(5L, "owner@example.com", "platform-identity:1", "en")), status.name());
        }
        assertEquals(Code.INVITEE_ADMINISTERS_PLATFORM, refusal(() -> capability.requireIdentityEmail(10L)),
            "an invitation from before does not count either");
        verify(setupTokenRepository, never()).save(any());
        verify(notification, never()).send(any());
    }

    /** Identity-auth BRX-IA-ONBOARD-002: whoever has no staff credentials sets them up, also with an account that is active. */
    @Test
    void whoeverCannotSignInAsStaffGetsASetup() {
        Identity identity = invitee(IdentityStatus.ACTIVE);
        when(platformAdminRepository.findByIdentityId(10L)).thenReturn(Optional.of(admin(PlatformAdminStatus.REVOKED)));
        when(idGenerator.nextId()).thenReturn(11L, 12L, 13L);

        assertTrue(capability.sendSetupIfRequired(5L, "owner@example.com", "platform-identity:1", "en"),
            "an administrator until yesterday, who only ever had a passkey");
        identity.setPasswordHash("hash");
        assertTrue(capability.sendSetupIfRequired(5L, "owner@example.com", "platform-identity:1", "en"),
            "no second factor: the staff login does not let them in");
        setStaffCredentials(identity);
        identity.setPasswordHash(null);
        assertTrue(capability.sendSetupIfRequired(5L, "owner@example.com", "platform-identity:1", "en"), "no password");

        ArgumentCaptor<NotificationRequest> mails = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notification, times(3)).send(mails.capture());
        for (NotificationRequest mail : mails.getAllValues()) {
            assertEquals("owner@example.com", mail.recipientEmail());
            assertEquals(NotificationTemplateKeys.TENANT_OWNER_SETUP_INITIAL, mail.templateKey());
        }
        verify(setupTokenRepository, times(3))
            .markActiveTokensUsed(eq(10L), eq(SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP), any());
        assertEquals("owner@example.com", capability.requireIdentityEmail(10L), "nothing keeps them from a tenant");
    }

    @Test
    void whoeverSignsInAsStaffAlreadyGetsNoSetup() {
        Identity identity = invitee(IdentityStatus.ACTIVE);
        setStaffCredentials(identity);
        for (Optional<PlatformAdmin> grant : List.of(Optional.<PlatformAdmin>empty(),
                Optional.of(admin(PlatformAdminStatus.REVOKED)))) {
            when(platformAdminRepository.findByIdentityId(10L)).thenReturn(grant);
            assertFalse(capability.sendSetupIfRequired(5L, "owner@example.com", "platform-identity:1", "en"));
        }
        verify(setupTokenRepository, never()).save(any());
        verify(notification, never()).send(any());
    }

    /**
     * Multi-tenant §5.7: a later member, whom the staff of a tenant has invited, sets up like a first owner. Their link
     * works as long as the invitation does, and the mail names the tenant; who has invited them stays out of both.
     */
    @Test
    void aColleagueWhoHasNoAccountGetsALinkThatWorksForSevenDays() {
        when(identityRepository.findIdByEmail("new.person@example.com")).thenReturn(Optional.empty());
        when(identityRepository.save(any(Identity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(idGenerator.nextId()).thenReturn(10L, 11L);
        OffsetDateTime before = OffsetDateTime.now();

        assertTrue(capability.sendMemberSetupIfRequired(5, "Acme", "New.Person@Example.com"));

        assertEquals(List.of("required"), unitOfWork.modes());
        verify(setupTokenRepository).markActiveTokensUsed(eq(10L), eq(SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP), any());
        ArgumentCaptor<SetupToken> link = ArgumentCaptor.forClass(SetupToken.class);
        verify(setupTokenRepository).save(link.capture());
        assertEquals(SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP, link.getValue().getPurpose());
        assertNull(link.getValue().getCreatedBy());
        Duration works = Duration.between(before, link.getValue().getExpiresAt());
        assertTrue(works.compareTo(Duration.ofDays(7)) >= 0 && works.compareTo(Duration.ofDays(7).plusMinutes(1)) < 0,
            works.toString());
        ArgumentCaptor<NotificationRequest> request = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notification).send(request.capture());
        NotificationRequest mail = request.getValue();
        assertEquals("new.person@example.com", mail.recipientEmail());
        assertEquals(5L, mail.tenantId());
        assertEquals(NotificationTemplateKeys.TENANT_MEMBER_SETUP, mail.templateKey());
        assertNull(mail.locale(), "the host's own language");
        String setupUrl = mail.variables().get("setupUrl");
        assertEquals(Map.of("setupUrl", setupUrl, "tenantName", "Acme", "days", "7"), mail.variables());
        assertTrue(setupUrl.startsWith(SETUP_BASE_URL + "#token="), "the token rides in the fragment");
    }

    @Test
    void aColleagueIsSetUpOrRefusedLikeAFirstOwner() {
        Identity identity = invitee(IdentityStatus.ACTIVE);
        assertTrue(capability.sendMemberSetupIfRequired(5, "Acme", "owner@example.com"), "an account without credentials");

        setStaffCredentials(identity);
        assertFalse(capability.sendMemberSetupIfRequired(5, "Acme", "owner@example.com"));

        identity.setStatus(IdentityStatus.DISABLED);
        assertEquals(Code.INVITEE_ACCOUNT_CLOSED,
            refusal(() -> capability.sendMemberSetupIfRequired(5, "Acme", "owner@example.com")));
        when(platformAdminRepository.findByIdentityId(10L)).thenReturn(Optional.of(admin(PlatformAdminStatus.ACTIVE)));
        assertEquals(Code.INVITEE_ADMINISTERS_PLATFORM,
            refusal(() -> capability.sendMemberSetupIfRequired(5, "Acme", "owner@example.com")));
        verify(notification).send(any());
    }

    private Identity invitee(IdentityStatus status) {
        Identity identity = new Identity("owner@example.com", "owner@example.com");
        identity.setId(10L);
        identity.setStatus(status);
        when(identityRepository.findIdByEmail("owner@example.com")).thenReturn(Optional.of(10L));
        when(identityRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(identity));
        when(identityRepository.findById(10L)).thenReturn(Optional.of(identity));
        return identity;
    }

    private static void setStaffCredentials(Identity identity) {
        identity.setPasswordHash("hash");
        identity.setMfaSecretEncrypted("encrypted");
        identity.setMfaEnabled(true);
    }

    private static PlatformAdmin admin(PlatformAdminStatus status) {
        PlatformAdmin admin = new PlatformAdmin();
        admin.setId(20L);
        admin.setIdentityId(10L);
        admin.setRole(PlatformAdminRole.PLATFORM_SUPER_ADMIN);
        admin.setStatus(status);
        return admin;
    }

    private static Code refusal(Executable call) {
        return assertThrows(IdentitySetupException.class, call).code();
    }

    @Test
    void emailLookupsRunInAReadOnlyUnitOfWork() {
        Identity identity = new Identity("owner@example.com", "owner@example.com");
        identity.setStatus(IdentityStatus.ACTIVE);
        when(identityRepository.findById(10L)).thenReturn(Optional.of(identity));

        assertEquals("owner@example.com", capability.requireIdentityEmail(10L));
        assertEquals("owner@example.com", capability.requireActiveIdentityEmail(10L));
        assertEquals(List.of("readOnly", "readOnly"), unitOfWork.modes());
    }
}
