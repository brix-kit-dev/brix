/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.capability;

import io.runtime.sdk.annotation.Since;
import io.runtime.sdk.error.BrixException;

/**
 * Opens the session in which the first platform administrator of an installation is created. The identity Owner provides
 * it, and only the identity protocol surface uses it (super-admin {@code BRX-SA-BOOT-004}, identity-auth
 * {@code BRX-IA-ONBOARD-004}); it is no capability for plugins.
 *
 * <p>Nobody has signed in to such a session: whoever has the installation's setup code opens it. So it is a contract of
 * its own and not a part of {@link IdentityAccountCapability}.</p>
 *
 * @since 3.4.0
 */
@Since("3.4.0")
public interface BootstrapSessionCapability {

    /**
     * Exchanges the setup code for a session. The session that was opened before this one ends with it.
     *
     * @param setupCode what the caller has presented, or {@code null} when they presented nothing
     * @param clientIp  source address for the audit record, may be {@code null}
     * @return the session
     * @throws BrixException when there is none, with a stable code: of the category {@code INVALID} only when it is not
     *     the installation's setup code, of {@code CONFLICT} when the bootstrap is not enabled, when the time in which
     *     the installation takes its setup code is over, or when the bootstrap is over and the code is right, and of
     *     another category when it could not be judged or this host cannot sign the token
     */
    BootstrapSession open(String setupCode, String clientIp);

    /**
     * A session of the bootstrap.
     *
     * @param accessToken      the session's token, which the creation of the first administrator takes and nothing else
     * @param expiresInSeconds how long the session lasts; nothing renews it
     */
    record BootstrapSession(String accessToken, long expiresInSeconds) {

        public BootstrapSession {
            if (accessToken == null || accessToken.isBlank()) {
                throw new IllegalArgumentException("accessToken must not be blank");
            }
            if (expiresInSeconds < 1) {
                throw new IllegalArgumentException("expiresInSeconds must be positive");
            }
        }

        @Override
        public String toString() {
            return "BootstrapSession[accessToken=<redacted>, expiresInSeconds=" + expiresInSeconds + "]";
        }
    }
}
