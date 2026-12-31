/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import io.brix.platform.audit.api.PlatformAuditActions;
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
import io.brix.platform.identity.internal.ResetPlatformAdminCommand;
import io.brix.platform.identity.internal.RevokePlatformAdminCommand;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * Owner-side implementation of the contract for the platform administrators: the list, whoever is added, and what one of
 * them does to another.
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
    private final IdentityAuditFacts auditFacts;

    /**
     * Creates the platform identity administration service.
     */
    public PlatformIdentityAdministrationService(
            IdentityRepository identityRepository,
            PlatformAdminRepository platformAdminRepository,
            PlatformCredentials credentials,
            PlatformSetupLinks setupLinks,
            IdGenerator idGenerator,
            Optional<NotificationCapability> notificationCapability,
            IdentityAuditFacts auditFacts) {
        this.identityRepository = identityRepository;
        this.platformAdminRepository = platformAdminRepository;
        this.credentials = credentials;
        this.setupLinks = setupLinks;
        this.idGenerator = idGenerator;
        this.notificationCapability = notificationCapability;
        this.auditFacts = auditFacts;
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
        requireSetupLinks("added");
        Identity person = saveNew(email, command.username().trim());
        PlatformAdmin grant = new PlatformAdmin(person.getId(), PlatformAdminRole.PLATFORM_SUPER_ADMIN);
        grant.setId(idGenerator.nextId());
        grant.setNotes(command.notes());
        grant.setCreatedBy(command.actorIdentityId());
        platformAdminRepository.saveAndFlush(grant);
        setupLinks.sendForFirstSetup(person, command.actorIdentityId());
        return new PlatformAdminCreationView(grant.getId(), person.getId(), true);
    }

    /** Whoever is added or reset gets in with a link that is in their mail. A host that cannot send one says so. */
    private void requireSetupLinks(String done) {
        if (notificationCapability.isEmpty()) {
            log.error("[PlatformIdentity] no administrator is {}: this host has no module that sends mail", done);
            throw new PlatformIdentityAdministrationException(Code.NOTIFICATION_PROVIDER_MISSING);
        }
        if (!setupLinks.hasPage()) {
            throw new PlatformIdentityAdministrationException(Code.SETUP_BASE_URL_NOT_CONFIGURED);
        }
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
    public void resetAdministrator(ResetPlatformAdminCommand command) {
        Long actorId = command.actorIdentityId();
        Long personId = lockBoth(actorId, command.administratorId());
        if (personId.equals(actorId)) {
            throw new PlatformIdentityAdministrationException(Code.OWN_ACCOUNT);
        }
        PlatformAdmin grant = withdrawLinksAndLockGrant(personId);
        if (credentials.lockedObstacle(personId).isPresent()) {
            throw new PlatformIdentityAdministrationException(Code.ADMINISTRATOR_NOT_ACTIVE);
        }
        requireSetupLinks("reset");
        auditFacts.recordForAdministrator(PlatformAuditActions.SUPER_ADMIN_PASSWORD_RESET, actorId,
            command.administratorId(), command.reason(), command.confirmation());
        credentials.removeAll(personId, actorId, IdentityAuditFacts.setupReason(SetupTokenPurposes.ADMINISTRATOR_RESET));
        grant.setMfaEnabled(false);
        platformAdminRepository.save(grant);
        setupLinks.sendForAdministrator(identityRepository.findById(personId).orElseThrow(),
            identityRepository.findById(actorId).orElseThrow());
    }

    /**
     * {@inheritDoc}
     *
     * <p>One administrator always stays (super-admin {@code BRX-SA-SEC-006}): whoever does this is one behind the lock of
     * their own row, and does not do it to themselves.</p>
     */
    @Override
    public void revokeAdministrator(RevokePlatformAdminCommand command) {
        Long actorId = command.actorIdentityId();
        Long personId = lockBoth(actorId, command.administratorId());
        if (personId.equals(actorId)) {
            throw new PlatformIdentityAdministrationException(
                platformAdminRepository.countCompletedFormalSuperAdmins() > 1 ? Code.OWN_ACCOUNT
                    : Code.LAST_ADMINISTRATOR);
        }
        PlatformAdmin grant = withdrawLinksAndLockGrant(personId);
        grant.revoke(actorId, command.reason());
        platformAdminRepository.save(grant);
        auditFacts.recordForAdministrator(PlatformAuditActions.SUPER_ADMIN_REVOKED, actorId, grant.getId(),
            command.reason(), null);
    }

    /**
     * Locks the rows of whoever does something to an administrator and of that administrator, the lower ID first: two who
     * do it to each other at the same time take turns, and the second finds that they are none any more.
     *
     * @return whose grant it is
     */
    private Long lockBoth(Long actorId, Long administratorId) {
        Optional<Long> person = platformAdminRepository.findIdentityIdById(administratorId);
        Stream.concat(Stream.of(actorId), person.stream()).distinct().sorted()
            .forEachOrdered(identityRepository::findByIdForUpdate);
        if (!credentials.lockedInForce(actorId)) {
            throw new PlatformIdentityAdministrationException(Code.ACTOR_NOT_ACTIVE);
        }
        return person.orElseThrow(
            () -> new PlatformIdentityAdministrationException(Code.ADMINISTRATOR_NOT_FOUND));
    }

    /**
     * Makes the links useless that an administrator was sent, and locks their grant: links before grants, as everywhere.
     * An operator may end a grant with a statement of their own, so it is read here for the first time.
     */
    private PlatformAdmin withdrawLinksAndLockGrant(Long personId) {
        setupLinks.withdraw(personId);
        return platformAdminRepository.findByIdentityIdForUpdate(personId).filter(PlatformAdmin::isActive)
            .orElseThrow(() -> new PlatformIdentityAdministrationException(Code.ADMINISTRATOR_NOT_ACTIVE));
    }

    @Override
    public PlatformPageView<PlatformAdminView> listPlatformAdmins(PlatformPageRequest request) {
        Page<PlatformAdmin> page = findPlatformAdminPage(
            platformAdminStatus(request.status()),
            searchTerm(request.query()),
            pageable(request, adminSortProperty(request.sortBy())));
        List<Long> people = page.getContent().stream().map(PlatformAdmin::getIdentityId).toList();
        Map<Long, Identity> identities = identityRepository.findAllById(people).stream()
            .collect(Collectors.toMap(Identity::getId, Function.identity()));
        Set<Long> withAPasskey = credentials.withAPasskey(people);
        return new PlatformPageView<>(
            page.getContent().stream()
                .map(admin -> toView(admin, identities.get(admin.getIdentityId()),
                    withAPasskey.contains(admin.getIdentityId())))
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

    private static PlatformAdminView toView(PlatformAdmin admin, Identity identity, boolean withAPasskey) {
        String role = admin.getRole() == null ? null : admin.getRole().name();
        String status = admin.getStatus() == null ? null : admin.getStatus().name();
        return new PlatformAdminView(
            admin.getId(),
            admin.getIdentityId(),
            identity == null ? "" : identity.getUsername(),
            identity == null ? "" : identity.getEmail(),
            role,
            status,
            withAPasskey,
            admin.getNotes(),
            admin.getCreatedAt(),
            identity == null ? null : identity.getStatus().name(),
            identity == null ? null : identity.getLastLoginAt());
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
