/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import java.security.Principal;

import org.springframework.boot.actuate.endpoint.SecurityContext;

/**
 * Who may replay, discard or send a message again (standard-link plan §11.1, item 3 of the 22, D399): an operator who
 * used a key of their own on the management port. Somebody signed in otherwise is none, such as a user of the host's
 * that serves its management endpoints on the port its callers reach.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class MessageOperators {

    /** The role the management port gives an operator. */
    public static final String ROLE = "brix-operator";

    /** Nobody asked whom the management port knows as an operator. */
    public static final String UNAUTHENTICATED = "MESSAGE_OPERATOR_UNAUTHENTICATED";

    private MessageOperators() {
    }

    /**
     * Returns the operator who asks.
     *
     * @param security whom the port has authenticated
     * @return the operator's name, or {@code null} when it is no operator
     */
    public static String of(SecurityContext security) {
        Principal principal = security == null ? null : security.getPrincipal();
        return principal == null || principal.getName() == null || principal.getName().isBlank()
            || !security.isUserInRole(ROLE) ? null : principal.getName();
    }
}
