/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureauth.core;

/** A plugin class that decides on the name of its caller's role, through a type of its own: forbidden (T-29). */
public final class AuthorizesOnRoleName {

    private final Caller caller;

    /**
     * @param caller the caller, as the plugin sees it
     */
    public AuthorizesOnRoleName(Caller caller) {
        this.caller = caller;
    }

    /**
     * @return whether the caller may approve
     */
    public boolean mayApprove() {
        return caller.hasRole("ADMIN");
    }

    /** A caller with its roles. */
    public interface Caller {

        /**
         * @param role a role name
         * @return whether the caller has it
         */
        boolean hasRole(String role);
    }
}
