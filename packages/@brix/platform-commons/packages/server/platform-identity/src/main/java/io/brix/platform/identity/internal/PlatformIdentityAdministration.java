/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

/**
 * Internal contract for the platform administrators: who they are, who is added, and what one of them does to another.
 * They set up and sign in at the identity protocol surface (super-admin §6, §15.5).
 */
public interface PlatformIdentityAdministration {

    /** Stable contract identifier declared in Runtime descriptors. */
    String CONTRACT_ID = "brix.internal.platform.identity-administration";

    /**
     * Contract version; since 2.0.0 nobody sets up through this contract, 2.1.0 adds administrators, 2.2.0 resets and
     * revokes them, and 2.3.0 lists the state of their account and their last login.
     */
    String CONTRACT_VERSION = "2.3.0";

    /**
     * Lists platform administrators as an owner-side read projection.
     *
     * @param request pagination and sort request
     * @return page of platform administrator views
     */
    PlatformPageView<PlatformAdminView> listPlatformAdmins(PlatformPageRequest request);

    /**
     * Adds a platform administrator, always with an account of its own, and mails them the link to their setup. Nobody
     * can sign in to it until they have registered a passkey there (super-admin §15.4). When the link cannot be sent or
     * recorded, nobody is added.
     *
     * @param command whom to add, and who does it
     * @return the ids of the new administrator, nothing of the link
     * @throws PlatformIdentityAdministrationException when the mail address has an account already, whoever asks is no
     *         administrator any more, or this host sends no setup links
     * @since 3.4.0
     */
    PlatformAdminCreationView createAdministrator(CreatePlatformAdminCommand command);

    /**
     * Lets another administrator set up again (super-admin §8.2; identity-auth {@code BRX-IA-RECOVERY-001}, the second
     * way): their passkeys, recovery codes, platform sessions and earlier setup links are over at once, and a mail brings
     * them a new link. What the same person has as an employee stays. When the link cannot be sent, or the platform audit
     * cannot have it, they keep everything.
     *
     * @param command who sets up again, who asks for it, why, and how they made sure of the person
     * @throws PlatformIdentityAdministrationException when it is their own account, there is no such administrator or
     *         none any more, whoever asks is no administrator any more, or this host sends no setup links
     * @since 3.4.0
     */
    void resetAdministrator(ResetPlatformAdminCommand command);

    /**
     * Ends another administrator's access to the platform (super-admin §8.2, {@code BRX-SA-SEC-006}): their platform
     * sessions are over at once, and none of their passkeys, recovery codes and setup links lets them in again. Their
     * account stays, with what they are as an employee, and they hear of it by mail. One administrator always stays:
     * nobody revokes themselves, and of two who revoke each other at the same time one does.
     *
     * @param command who is revoked, by whom, and why
     * @throws PlatformIdentityAdministrationException when it is their own account, there is no such administrator or
     *         none any more, or whoever asks is no administrator any more
     * @since 3.4.0
     */
    void revokeAdministrator(RevokePlatformAdminCommand command);
}
