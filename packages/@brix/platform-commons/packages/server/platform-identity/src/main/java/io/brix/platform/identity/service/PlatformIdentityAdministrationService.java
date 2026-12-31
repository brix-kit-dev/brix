/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import io.brix.platform.identity.core.IdGenerator;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.enums.PlatformAdminRole;
import io.brix.platform.identity.enums.PlatformAdminStatus;
import io.brix.platform.identity.internal.CreatePlatformAdminCommand;
import io.brix.platform.identity.internal.PlatformAdminCreationView;
import io.brix.platform.identity.internal.PlatformAdminView;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.PlatformIdentityAdministrationException;
import io.brix.platform.identity.internal.PlatformIdentityAdministrationException.Code;
import io.brix.platform.identity.internal.PlatformPageRequest;
import io.brix.platform.identity.internal.PlatformPageView;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * Owner-side implementation of the contract for the platform administrators: the list, and whoever is added.
 */
public class PlatformIdentityAdministrationService implements PlatformIdentityAdministration {

    private static final Logger log = LoggerFactory.getLogger(PlatformIdentityAdministrationService.class);
    private static final int MAX_PAGE_SIZE = 200;

    private final IdentityRepository identityRepository;
    private final PlatformAdminRepository platformAdminRepository;
    private final PlatformCredentials credentials;
    private final PlatformSetupLinks setupLinks;
    private final IdGenerator idGenerator;
    private final Optional<NotificationCapability> notificationCapability;

    /**
     * Creates the platform identity administration service.
     */
    public PlatformIdentityAdministrationService(
            IdentityRepository identityRepository,
            PlatformAdminRepository platformAdminRepository,
            PlatformCredentials credentials,
            PlatformSetupLinks setupLinks,
            IdGenerator idGenerator,
            Optional<NotificationCapability> notificationCapability) {
        this.identityRepository = identityRepository;
        this.platformAdminRepository = platformAdminRepository;
        this.credentials = credentials;
        this.setupLinks = setupLinks;
        this.idGenerator = idGenerator;
        this.notificationCapability = notificationCapability;
    }

    @Override
    public PlatformAdminCreationView createAdministrator(CreatePlatformAdminCommand command) {
        // Their token says for some minutes more what they might do. Whoever has been kept out meanwhile must not leave
        // somebody behind who gets in.
        if (!credentials.lockedInForce(command.actorIdentityId())) {
            throw new PlatformIdentityAdministrationException(Code.ACTOR_NOT_ACTIVE);
        }
        String email = command.email().trim().toLowerCase(Locale.ROOT);
        if (identityRepository.existsByEmail(email)) {
            throw new PlatformIdentityAdministrationException(Code.EMAIL_REGISTERED);
        }
        if (notificationCapability.isEmpty()) {
            log.error("[PlatformIdentity] no administrator is added: this host has no module that sends mail");
            throw new PlatformIdentityAdministrationException(Code.NOTIFICATION_PROVIDER_MISSING);
        }
        if (!setupLinks.hasPage()) {
            throw new PlatformIdentityAdministrationException(Code.SETUP_BASE_URL_NOT_CONFIGURED);
        }
        Identity person = saveNew(email, command.username().trim());
        PlatformAdmin grant = new PlatformAdmin(person.getId(), PlatformAdminRole.PLATFORM_SUPER_ADMIN);
        grant.setId(idGenerator.nextId());
        grant.setNotes(command.notes());
        grant.setCreatedBy(command.actorIdentityId());
        platformAdminRepository.saveAndFlush(grant);
        setupLinks.sendForFirstSetup(person, command.actorIdentityId());
        return new PlatformAdminCreationView(grant.getId(), person.getId(), true);
    }

    /** Saves an account that nobody can sign in to yet: it has no password, and its setup is still to come. */
    private Identity saveNew(String email, String username) {
        Identity person = new Identity(email, username);
        person.setId(idGenerator.nextId());
        try {
            return identityRepository.saveAndFlush(person);
        } catch (PersistenceCapabilityException failed) {
            // Somebody else took the address after it was looked up: the database lets one of them have it.
            if (failed.code() == PersistenceCapabilityException.Code.UNIQUE_CONSTRAINT_VIOLATION) {
                throw new PlatformIdentityAdministrationException(Code.EMAIL_REGISTERED, failed);
            }
            throw failed;
        }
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
