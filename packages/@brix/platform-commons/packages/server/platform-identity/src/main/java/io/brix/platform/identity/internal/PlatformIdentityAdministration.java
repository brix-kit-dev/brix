/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

/**
 * Internal contract for the platform administrators' list. They set up and sign in at the identity protocol surface
 * (super-admin §6, §15.5).
 */
public interface PlatformIdentityAdministration {

    /** Stable contract identifier declared in Runtime descriptors. */
    String CONTRACT_ID = "brix.internal.platform.identity-administration";

    /** Contract version; since 2.0.0 nobody sets up through this contract. */
    String CONTRACT_VERSION = "2.0.0";

    /**
     * Lists platform administrators as an owner-side read projection.
     *
     * @param request pagination and sort request
     * @return page of platform administrator views
     */
    PlatformPageView<PlatformAdminView> listPlatformAdmins(PlatformPageRequest request);
}
