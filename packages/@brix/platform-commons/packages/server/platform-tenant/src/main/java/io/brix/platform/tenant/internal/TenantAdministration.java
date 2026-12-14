/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.internal;

import java.util.Optional;

/**
 * Internal contract for platform-scoped tenant administration.
 *
 * <p>This contract is consumed only through Runtime Shell internal-contract
 * resolution. It intentionally returns DTOs and stable errors, never
 * repositories, entities, Spring services, or transaction handles.</p>
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
public interface TenantAdministration {

    /** Stable contract identifier declared in the Runtime descriptor. */
    String CONTRACT_ID = "brix.internal.tenant.administration";

    /**
     * Exact contract version. 1.1.0 added the tenant-targeted invitation lookup and the invitee
     * setup fan-out as default methods (root BRX-RS-CAP-019). 2.0.0 (Major, standard-link queue item
     * 39, 39c, D267): every failure is a {@link TenantAdministrationException} whose code declares
     * its category and is named {@code platform-tenant.<reason>}; the codes had no module before. 2.1.0 (Minor, 39g,
     * D269): {@link #createPendingTenant} refuses a code another tenant has with
     * {@code platform-tenant.tenant_code_exists}, and {@link #acceptFirstOwnerInvitation} an installation with no
     * tenant slot left with {@code platform-tenant.installation_quota_exceeded}, as 2.0.0 promised; they were an
     * {@code IllegalStateException} and a {@code QuotaExceededException} (root BRX-RS-CAP-019).
     */
    String CONTRACT_VERSION = "2.1.0";

    /**
     * Creates a pending tenant without creating a member, profile, or quota usage.
     *
     * @param command tenant creation command
     * @return tenant view
     */
    TenantAdministrationTenant createPendingTenant(CreatePendingTenantCommand command);

    /**
     * Lists tenants through the tenant Data Owner read projection.
     *
     * @param request pagination, sort, status, and search request
     * @return tenant page view
     */
    PlatformPageView<PlatformTenantView> listTenants(PlatformPageRequest request);

    /**
     * Returns the deployment installation quota and license admission view.
     *
     * @return quota view
     */
    InstallationQuotaView installationQuota();

    /**
     * Returns the latest FIRST_OWNER invitation status for a tenant.
     *
     * @param tenantId tenant identifier
     * @return latest invitation view when one exists
     * @deprecated introduced in contract 1.0.0, deprecated in 1.1.0, removed in 3.0.0 (root
     *     BRX-RS-CAP-022; 2.0.0 keeps it, as root CAP-023 asks six months of deprecation, D267).
     *     A bare id names no target tenant, so the runtime binds no tenant scope and
     *     the invitation table is refused; use {@link #latestFirstOwnerInvitation(FirstOwnerInvitationLookup)}
     */
    @Deprecated(since = "1.1.0")
    Optional<FirstOwnerInvitationView> latestFirstOwnerInvitation(Long tenantId);

    /**
     * Returns the latest FIRST_OWNER invitation status for a tenant. The runtime binds the Data
     * Owner's unit of work to the lookup's tenant (multi-tenant §6.4, platform targeted operations).
     *
     * @param lookup the tenant to look in
     * @return latest invitation view when one exists
     * @since contract 1.1.0
     */
    @SuppressWarnings("deprecation")
    default Optional<FirstOwnerInvitationView> latestFirstOwnerInvitation(FirstOwnerInvitationLookup lookup) {
        return latestFirstOwnerInvitation(lookup.tenantId());
    }

    /**
     * Creates a FIRST_OWNER invitation and sends the managed notification.
     *
     * @param command invitation command
     * @return invitation view without token or URL
     */
    FirstOwnerInvitationView createFirstOwnerInvitation(CreateFirstOwnerInvitationCommand command);

    /**
     * Revokes and replaces the pending FIRST_OWNER invitation.
     *
     * @param command resend command
     * @return new invitation view without token or URL
     */
    FirstOwnerInvitationView resendFirstOwnerInvitation(ResendFirstOwnerInvitationCommand command);

    /**
     * Revokes a pending FIRST_OWNER invitation.
     *
     * @param command revoke command
     */
    void revokeFirstOwnerInvitation(RevokeFirstOwnerInvitationCommand command);

    /**
     * Accepts a FIRST_OWNER invitation for the authenticated actor identity.
     *
     * @param command acceptance command
     * @return acceptance result
     */
    FirstOwnerAcceptanceResult acceptFirstOwnerInvitation(AcceptFirstOwnerInvitationCommand command);

    /**
     * Sends the pending FIRST_OWNER invitations of an invitee who just completed identity setup.
     * The runtime delivers the identity owner's fact with the {@code first-owner-invitee-setup-fanout}
     * scope, keyed by that identity's e-mail (multi-tenant §6.4); this method only runs inside it.
     *
     * @param identityId identity that completed setup
     * @since contract 1.1.0
     */
    default void sendPendingFirstOwnerInvitationsAfterSetup(Long identityId) {
        throw new UnsupportedOperationException("This provider does not send FIRST_OWNER invitations");
    }
}
