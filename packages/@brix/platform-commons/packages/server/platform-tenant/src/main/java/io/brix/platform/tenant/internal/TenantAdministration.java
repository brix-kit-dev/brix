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
     * {@code platform-tenant.tenant_code_exists}, and the acceptance of an invitation an installation with no
     * tenant slot left with {@code platform-tenant.installation_quota_exceeded}, as 2.0.0 promised; they were an
     * {@code IllegalStateException} and a {@code QuotaExceededException} (root BRX-RS-CAP-019). 3.0.0 (Major,
     * convergence list point 45x-14, D384): an invitation is looked up in its tenant only; the lookup by a bare id,
     * for which the runtime bound no tenant and which it so refused, is gone. No method has a default any more. 4.0.0
     * (Major, multi-tenant list 1, point 2): a tenant's status is a name of the multi-tenant blueprint (§1.2) in the
     * views and in the filter of {@link #listTenants}; {@code SUSPENDED} and {@code TERMINATED} are gone. 5.0.0 (Major,
     * multi-tenant list 1, point 6): the method that sent invitations after an invitee's setup is gone. Only
     * platform-tenant's own event handler called it, which goes to a service of the plugin now. 6.0.0 (Major, point
     * 7): so is the one that accepted an invitation, which only platform-tenant's own endpoint called. 6.1.0 (Minor,
     * multi-tenant list 2, point 15) added {@link #changeTenantStatus}.
     */
    String CONTRACT_VERSION = "6.1.0";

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
     * Returns the latest FIRST_OWNER invitation status for a tenant. The runtime binds the Data
     * Owner's unit of work to the lookup's tenant (multi-tenant §6.4, platform targeted operations).
     *
     * @param lookup the tenant to look in
     * @return latest invitation view when one exists
     * @since contract 1.1.0
     */
    Optional<FirstOwnerInvitationView> latestFirstOwnerInvitation(FirstOwnerInvitationLookup lookup);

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
     * Takes a tenant out of use, which keeps its members out from their next call on and frees its place in the
     * installation's quota, or puts it back into use, which needs a place again (multi-tenant §1.2, §8.1). A tenant that
     * is so already stays as it is. An archived one, which nothing makes yet, only comes back.
     *
     * @param command the tenant, what it becomes, and why
     * @throws TenantAdministrationException {@code platform-tenant.tenant_not_found},
     *     {@code platform-tenant.tenant_status_not_changeable} for one that waits for its first owner or is deleted,
     *     and for an archived one that is to go out of use,
     *     {@code platform-tenant.installation_quota_exceeded} when there is no place for it
     * @since contract 6.1.0
     */
    void changeTenantStatus(ChangeTenantStatusCommand command);
}
