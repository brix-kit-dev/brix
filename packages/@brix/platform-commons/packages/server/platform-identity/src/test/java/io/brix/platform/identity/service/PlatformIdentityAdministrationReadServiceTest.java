/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;

import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.enums.PlatformAdminRole;
import io.brix.platform.identity.enums.PlatformAdminStatus;
import io.brix.platform.identity.internal.CompletePlatformSetupCommand;
import io.brix.platform.identity.internal.PlatformPageRequest;
import io.brix.platform.identity.internal.SetupLinkRefusedException;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;

class PlatformIdentityAdministrationReadServiceTest {

    private final IdentityRepository identityRepository = mock(IdentityRepository.class);
    private final PlatformAdminRepository platformAdminRepository = mock(PlatformAdminRepository.class);

    @Test
    void listPlatformAdminsReturnsIdentityOwnerWhitelistView() {
        OffsetDateTime createdAt = OffsetDateTime.parse("2026-07-28T12:00:00Z");
        PlatformAdmin admin = new PlatformAdmin(100L, PlatformAdminRole.PLATFORM_SUPER_ADMIN);
        admin.setId(10L);
        admin.setStatus(PlatformAdminStatus.ACTIVE);
        admin.setMfaEnabled(true);
        admin.setNotes("ops");
        admin.setCreatedAt(createdAt);
        Identity identity = new Identity("admin@example.invalid", "admin");
        identity.setId(100L);
        identity.setStatus(IdentityStatus.ACTIVE);
        identity.setPasswordHash("must-not-leak");
        identity.setMfaSecretEncrypted("must-not-leak");
        when(platformAdminRepository.findPlatformAdminPageByStatusAndTerm(
                eq(PlatformAdminStatus.ACTIVE), eq("admin"), any()))
            .thenReturn(new PageImpl<>(List.of(admin)));
        when(identityRepository.findAllById(List.of(100L))).thenReturn(List.of(identity));

        var page = service().listPlatformAdmins(new PlatformPageRequest(
            0,
            20,
            "createdAt",
            true,
            "ACTIVE",
            "admin"));

        assertEquals(1, page.totalElements());
        assertEquals(10L, page.content().get(0).adminId());
        assertEquals(100L, page.content().get(0).identityId());
        assertEquals("admin@example.invalid", page.content().get(0).email());
        assertEquals("PLATFORM_SUPER_ADMIN", page.content().get(0).role());
        verify(platformAdminRepository).findPlatformAdminPageByStatusAndTerm(
                eq(PlatformAdminStatus.ACTIVE), eq("admin"), any());
    }

    @Test
    void listPlatformAdminsUsesTypeStableQueryWhenSearchTermIsBlank() {
        when(platformAdminRepository.findAll(any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));

        service().listPlatformAdmins(new PlatformPageRequest(
            0,
            20,
            "createdAt",
            true,
            null,
            " "));

        verify(platformAdminRepository).findAll(any(org.springframework.data.domain.Pageable.class));
    }

    /** An administrator sets up with a passkey, on the hosted page; no link is looked up here any more. */
    @Test
    void theOlderSetupTakesNoLink() {
        assertThrows(SetupLinkRefusedException.class, () -> service().validateSetupToken("link"));
        assertThrows(SetupLinkRefusedException.class, () -> service().initTotp("link"));
        assertThrows(SetupLinkRefusedException.class, () -> service().completeSetup(
            new CompletePlatformSetupCommand("link", "challenge", "password", "123456")));
        verifyNoInteractions(identityRepository, platformAdminRepository);
    }

    private PlatformIdentityAdministrationService service() {
        return new PlatformIdentityAdministrationService(identityRepository, platformAdminRepository);
    }
}
