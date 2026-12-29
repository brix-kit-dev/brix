/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.platform.identity.service;

import java.time.OffsetDateTime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.entity.BootstrapState;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.enums.PlatformAdminRole;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;

/**
 * Closes bootstrap once the first formal super admin has completed setup.
 *
 * <p>A setup takes the bootstrap's row with {@link #lock()} before any other row. Once the administrator has a passkey
 * it calls {@link #completeIfEligible(Long)} in the same unit of work.</p>
 */
public class BootstrapCompletionListener {

    private static final Logger log = LoggerFactory.getLogger(BootstrapCompletionListener.class);

    private final BootstrapStateRepository bootstrapStateRepository;
    private final IdentityRepository identityRepository;
    private final PlatformAdminRepository platformAdminRepository;
    private final SetupTokenRepository setupTokenRepository;
    private final IdentityAuditFacts auditFacts;

    public BootstrapCompletionListener(
            BootstrapStateRepository bootstrapStateRepository,
            IdentityRepository identityRepository,
            PlatformAdminRepository platformAdminRepository,
            SetupTokenRepository setupTokenRepository,
            IdentityAuditFacts auditFacts) {
        this.bootstrapStateRepository = bootstrapStateRepository;
        this.identityRepository = identityRepository;
        this.platformAdminRepository = platformAdminRepository;
        this.setupTokenRepository = setupTokenRepository;
        this.auditFacts = auditFacts;
    }

    /**
     * Lets one setup of an administrator be completed at a time, and none while another first administrator is created:
     * each of them may end what the other one has begun.
     */
    void lock() {
        bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID);
    }

    public boolean completeIfEligible(Long identityId) {
        if (identityId == null) {
            return false;
        }
        BootstrapState state = bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID)
                .orElse(null);
        if (state == null || state.isCompleted()) {
            return false;
        }

        Identity identity = identityRepository.findById(identityId).orElse(null);
        PlatformAdmin admin = platformAdminRepository.findByIdentityId(identityId).orElse(null);
        if (identity == null || admin == null
                || identity.getStatus() != IdentityStatus.ACTIVE
                // They have registered a passkey (super-admin §15.3).
                || !admin.isMfaEnabled()
                || !admin.isActive()
                || admin.getRole() != PlatformAdminRole.PLATFORM_SUPER_ADMIN) {
            return false;
        }

        state.complete(identityId);
        bootstrapStateRepository.save(state);

        // Links from before the bootstrap closed make no administrator after it (super-admin BRX-SA-BOOT-006).
        setupTokenRepository.useUpOfOthers(identityId, SetupTokenPurposes.INITIAL_SETUP, OffsetDateTime.now());
        deactivateBootstrapAnchors(identityId);
        log.warn("Platform bootstrap permanently closed by identity={}", identityId);
        return true;
    }

    private void deactivateBootstrapAnchors(Long completedByIdentityId) {
        for (PlatformAdmin bootstrapAdmin : platformAdminRepository.findByRole(PlatformAdminRole.BOOTSTRAP)) {
            Long bootstrapIdentityId = bootstrapAdmin.getIdentityId();
            if (bootstrapIdentityId == null) {
                continue;
            }

            identityRepository.findById(bootstrapIdentityId).ifPresent(bootstrapIdentity -> {
                bootstrapIdentity.setStatus(IdentityStatus.DISABLED);
                bootstrapIdentity.setPasswordHash(null);
                bootstrapIdentity.setMfaEnabled(false);
                bootstrapIdentity.setMfaSecretEncrypted(null);
                bootstrapIdentity.setTokenVersion(bootstrapIdentity.getTokenVersion() + 1);
                identityRepository.save(bootstrapIdentity);

                String anchor = String.valueOf(bootstrapIdentity.getId());
                auditFacts.record(PlatformAuditActions.BOOTSTRAP_ADMIN_DEACTIVATED, completedByIdentityId, "BOOTSTRAP", anchor,
                        IdentityAuditFacts.REASON_BOOTSTRAP_COMPLETED);
                auditFacts.record(PlatformAuditActions.IDENTITY_DISABLED, completedByIdentityId, "IDENTITY", anchor,
                        IdentityAuditFacts.REASON_BOOTSTRAP_COMPLETED);
            });
        }
    }
}