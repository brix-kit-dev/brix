/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import java.security.Principal;

import org.springframework.boot.actuate.endpoint.SecurityContext;

/** Operators whom the management port has authenticated. */
public final class TestOperators {

    /** One of them. */
    public static final SecurityContext ALICE = named("ops-alice");

    /** Somebody the port knows who is no operator, such as a user signed in to the host. */
    public static final SecurityContext USER = new SecurityContext() {
        @Override
        public Principal getPrincipal() {
            return () -> "member-2001";
        }

        @Override
        public boolean isUserInRole(String role) {
            return false;
        }
    };

    private TestOperators() {
    }

    /**
     * Returns what the management port says of an operator.
     *
     * @param name the operator's name
     * @return the operator, authenticated
     */
    public static SecurityContext named(String name) {
        return new SecurityContext() {
            @Override
            public Principal getPrincipal() {
                return () -> name;
            }

            @Override
            public boolean isUserInRole(String role) {
                return MessageOperators.ROLE.equals(role);
            }
        };
    }
}
