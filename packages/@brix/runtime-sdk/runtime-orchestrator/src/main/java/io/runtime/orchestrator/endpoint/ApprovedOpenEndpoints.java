/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.util.Set;

import io.runtime.orchestrator.endpoint.EndpointAccessPolicy.AuthenticationMode;

/**
 * The platform's list of endpoints it serves without a verified caller (root BRX-RS-SECURITY-001, S-1; standard-link
 * plan D300).
 *
 * <p>An endpoint whose {@code authentication.mode} is not {@code required} reaches its handler with whoever calls it,
 * so a manifest cannot decide that on its own. The host compares every such endpoint with this list before it publishes
 * any entry, and does not start when one is missing here or differs in its module, id, method, path or mode. Adding an
 * endpoint is a security decision, reviewed as a change of this file.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class ApprovedOpenEndpoints {

    private static final String PLATFORM_ADMIN = "platform-admin";

    private static final Set<EndpointRouteDeclaration> APPROVED = Set.of(
        // super-admin §6: whether the platform still waits for its first administrator, which nobody can have signed in
        // to ask.
        anonymous("platform.bootstrap.status.v1", "GET", "/api/platform/bootstrap/status"),
        // The exchange of the setup code for a bootstrap session, until it moves to the identity protocol surface
        // (super-admin §6).
        anonymous("platform.bootstrap.session.v1", "POST", "/api/platform/bootstrap/session"),
        // EX-2026-002: the legacy platform login and setup, which identity-auth M1 slice 4 deletes.
        anonymous("platform.auth.login.v1", "POST", "/api/platform/auth/login"),
        anonymous("platform.auth.login.totp.v1", "POST", "/api/platform/auth/login/totp"),
        setupToken("platform.auth.setup.validate.v1", "GET", "/api/platform/auth/setup/validate"),
        setupToken("platform.auth.setup.totp.init.v1", "POST", "/api/platform/auth/setup/totp/init"),
        setupToken("platform.auth.setup.complete.v1", "POST", "/api/platform/auth/setup/complete"));

    private ApprovedOpenEndpoints() {
    }

    /**
     * Returns the approved endpoints.
     *
     * @return the list, unmodifiable
     */
    public static Set<EndpointRouteDeclaration> all() {
        return APPROVED;
    }

    private static EndpointRouteDeclaration anonymous(String endpointId, String method, String path) {
        return new EndpointRouteDeclaration(PLATFORM_ADMIN, endpointId, method, path, AuthenticationMode.ANONYMOUS);
    }

    private static EndpointRouteDeclaration setupToken(String endpointId, String method, String path) {
        return new EndpointRouteDeclaration(PLATFORM_ADMIN, endpointId, method, path, AuthenticationMode.SETUP_TOKEN);
    }
}
