/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

/**
 * Internal contract for the platform administrators: who they are, and who is added. They set up and sign in at the
 * identity protocol surface (super-admin §6, §15.5).
 */
public interface PlatformIdentityAdministration {

    /** Stable contract identifier declared in Runtime descriptors. */
    String CONTRACT_ID = "brix.internal.platform.identity-administration";

    /** Contract version; since 2.0.0 nobody sets up through this contract, and 2.1.0 adds administrators. */
    String CONTRACT_VERSION = "2.1.0";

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
}
