/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureauth.core;

import io.runtime.sdk.plugin.AccessDecision;

/** A plugin that lets a caller approve on a permission code that the runtime checked: allowed. */
public final class AuthorizesOnPermission {

    private final AccessDecision access;

    public AuthorizesOnPermission(AccessDecision access) {
        this.access = access;
    }

    public boolean mayApprove() {
        return access.permissions().contains("fixture:order:approve");
    }
}
