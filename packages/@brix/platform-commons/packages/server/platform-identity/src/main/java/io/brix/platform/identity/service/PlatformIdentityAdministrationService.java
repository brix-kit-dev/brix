/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.enums.PlatformAdminStatus;
import io.brix.platform.identity.internal.CompletePlatformSetupCommand;
import io.brix.platform.identity.internal.PlatformAdminView;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.PlatformPageRequest;
import io.brix.platform.identity.internal.PlatformPageView;
import io.brix.platform.identity.internal.PlatformSetupCompletionView;
import io.brix.platform.identity.internal.SetupLinkRefusedException;
import io.brix.platform.identity.internal.SetupTokenView;
import io.brix.platform.identity.internal.SetupTotpChallengeView;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;

/**
 * Owner-side implementation of the platform administrators' list.
 *
 * <p>The older setup with a password and TOTP takes no link any more: an administrator sets up on the hosted page, with
 * a passkey (super-admin §15.5, {@link PlatformSetup}). Its three methods go with the older login (EX-2026-002).</p>
 */
public class PlatformIdentityAdministrationService implements PlatformIdentityAdministration {

    private static final int MAX_PAGE_SIZE = 200;

    private final IdentityRepository identityRepository;
    private final PlatformAdminRepository platformAdminRepository;

    /**
     * Creates the platform identity administration service.
     */
    public PlatformIdentityAdministrationService(
            IdentityRepository identityRepository,
            PlatformAdminRepository platformAdminRepository) {
        this.identityRepository = identityRepository;
        this.platformAdminRepository = platformAdminRepository;
    }

    @Override
    public SetupTokenView validateSetupToken(String setupToken) {
        throw noLongerHere();
    }

    @Override
    public SetupTotpChallengeView initTotp(String setupToken) {
        throw noLongerHere();
    }

    @Override
    public PlatformSetupCompletionView completeSetup(CompletePlatformSetupCommand command) {
        throw noLongerHere();
    }

    private static SetupLinkRefusedException noLongerHere() {
        return new SetupLinkRefusedException("setup token is invalid");
    }

    @Override
    public PlatformPageView<PlatformAdminView> listPlatformAdmins(PlatformPageRequest request) {
        Page<PlatformAdmin> page = findPlatformAdminPage(
            platformAdminStatus(request.status()),
            searchTerm(request.query()),
            pageable(request, adminSortProperty(request.sortBy())));
        Map<Long, Identity> identities = identityRepository.findAllById(page.getContent().stream()
                .map(PlatformAdmin::getIdentityId)
                .toList())
            .stream()
            .collect(Collectors.toMap(Identity::getId, Function.identity()));
        return new PlatformPageView<>(
            page.getContent().stream()
                .map(admin -> toView(admin, identities.get(admin.getIdentityId())))
                .toList(),
            page.getNumber(),
            page.getSize(),
            page.getTotalElements(),
            page.getTotalPages(),
            page.isFirst(),
            page.isLast());
    }

    private Page<PlatformAdmin> findPlatformAdminPage(
            PlatformAdminStatus status,
            String term,
            Pageable pageable) {
        if (term == null) {
            return status == null
                    ? platformAdminRepository.findAll(pageable)
                    : platformAdminRepository.findPlatformAdminPageByStatus(status, pageable);
        }
        return status == null
                ? platformAdminRepository.findPlatformAdminPageByTerm(term, pageable)
                : platformAdminRepository.findPlatformAdminPageByStatusAndTerm(status, term, pageable);
    }

    private static PlatformAdminView toView(PlatformAdmin admin, Identity identity) {
        String role = admin.getRole() == null ? null : admin.getRole().name();
        String status = admin.getStatus() == null ? null : admin.getStatus().name();
        return new PlatformAdminView(
            admin.getId(),
            admin.getIdentityId(),
            identity == null ? "" : identity.getUsername(),
            identity == null ? "" : identity.getEmail(),
            role,
            status,
            admin.isMfaEnabled(),
            admin.getNotes(),
            admin.getCreatedAt());
    }

    private static Pageable pageable(PlatformPageRequest request, String sortProperty) {
        int page = Math.max(0, request.page());
        int size = Math.max(1, Math.min(MAX_PAGE_SIZE, request.size()));
        Sort.Direction direction = request.descending() ? Sort.Direction.DESC : Sort.Direction.ASC;
        return org.springframework.data.domain.PageRequest.of(page, size, Sort.by(direction, sortProperty));
    }

    private static String adminSortProperty(String requested) {
        if (requested == null || requested.isBlank()) {
            return "createdAt";
        }
        return switch (requested) {
            case "adminId", "id" -> "id";
            case "identityId" -> "identityId";
            case "role" -> "role";
            case "status" -> "status";
            case "createdAt" -> "createdAt";
            default -> "createdAt";
        };
    }

    private static String searchTerm(String query) {
        return query == null || query.isBlank() ? null : query.trim();
    }

    private static PlatformAdminStatus platformAdminStatus(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return PlatformAdminStatus.valueOf(value);
    }
}
