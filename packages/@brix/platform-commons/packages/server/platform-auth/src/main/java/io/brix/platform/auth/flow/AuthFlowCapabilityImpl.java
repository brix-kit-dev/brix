/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package io.brix.platform.auth.flow;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.runtime.sdk.capability.AuthFlowCapability;
import io.runtime.sdk.capability.AuthFlowCapability.AuthFlowException;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.IdentityRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAdminRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginDecision;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.PasswordCapability;
import io.runtime.sdk.capability.registry.Capability;
import io.runtime.sdk.capability.registry.CapabilityLevel;

/**
 * The platform console's own login: a platform administrator's password, then the code of the authenticator app.
 *
 * <p>The identity's owner decides every attempt through {@link IdentityAccountCapability}: it reads the identity and
 * its platform grant, counts the failures of both steps together and locks this login after too many (root
 * BRX-RS-SECURITY-014). This class checks the password, signs the challenge for the second step and hands the second
 * step to {@link MfaLoginSupport}. Identity-auth M1 slice 4 deletes it.</p>
 *
 * @since 3.2.0
 */
@Capability(
    type = AuthFlowCapability.class,
    name = "platform-auth-flow",
    description = "The platform console's own login: a password, then an authenticator code.",
    level = CapabilityLevel.CORE
)
public class AuthFlowCapabilityImpl implements AuthFlowCapability {

    private static final Logger log = LoggerFactory.getLogger(AuthFlowCapabilityImpl.class);

    private static final String IDENTITY_STATUS_ACTIVE = "ACTIVE";
    private static final String IDENTITY_STATUS_PENDING_SETUP = "PENDING_SETUP";

    private final IdentityAccountCapability identityAccountCapability;
    private final PasswordCapability passwordCapability;
    private final JwtIssuerCapability jwtIssuerCapability;
    private final Supplier<MfaLoginSupport> mfaLoginSupportSupplier;
    private final PlatformLoginLockoutProperties lockoutProperties;

    /**
     * Creates the login.
     *
     * @param identityAccountCapability the identity owner's capability
     * @param passwordCapability checks the password against its hash
     * @param jwtIssuerCapability signs the challenge for the second step
     * @param mfaLoginSupportSupplier the second step; absent, it fails as unavailable
     * @param lockoutProperties how many failures lock this login, and for how long
     */
    public AuthFlowCapabilityImpl(
            IdentityAccountCapability identityAccountCapability,
            PasswordCapability passwordCapability,
            JwtIssuerCapability jwtIssuerCapability,
            Supplier<MfaLoginSupport> mfaLoginSupportSupplier,
            PlatformLoginLockoutProperties lockoutProperties) {
        this.identityAccountCapability =
                Objects.requireNonNull(identityAccountCapability, "identityAccountCapability must not be null");
        this.passwordCapability = Objects.requireNonNull(passwordCapability, "passwordCapability must not be null");
        this.jwtIssuerCapability = Objects.requireNonNull(jwtIssuerCapability, "jwtIssuerCapability must not be null");
        this.mfaLoginSupportSupplier =
                Objects.requireNonNull(mfaLoginSupportSupplier, "mfaLoginSupportSupplier must not be null");
        this.lockoutProperties = Objects.requireNonNull(lockoutProperties, "lockoutProperties must not be null");
    }

    // ==================== AuthFlowCapability ====================

    @Override
    public LoginResult loginPlatformAdmin(LoginCommand command) {
        IdentityRecord identity = namedIdentity(command);
        // Spares the password check, which is slow on purpose. What counts is the owner's decision after it.
        if (identityAccountCapability.platformLoginLockedUntil(identity.id()).isPresent()) {
            throw platformLoginLocked(identity.id());
        }
        requireActive(identity, command);
        boolean passwordMatches = passwordMatches(command, identity);
        // Whoever is no platform administrator fails here with the right password, too, and is told nothing else.
        Optional<PlatformAdminRecord> admin = identityAccountCapability.findActivePlatformAdmin(identity.id());
        PlatformLoginDecision decision = identityAccountCapability.decidePlatformLogin(
                identity.id(), passwordMatches && admin.isPresent(),
                lockoutProperties.getMaxFailedAttempts(), lockoutProperties.getLockMinutes(), command.clientIp());
        if (decision == PlatformLoginDecision.LOCKED) {
            throw platformLoginLocked(identity.id());
        }
        if (decision != PlatformLoginDecision.PASSED || admin.isEmpty()) {
            log.warn("[AuthFlow] platform login failed — {}: identity={}",
                    passwordMatches ? "not an active platform admin" : "wrong password", identity.id());
            throw invalidCredentials();
        }
        log.info("[AuthFlow] platform admin login: identity={}, role={}", identity.id(), admin.get().adminRole());
        return buildPlatformAdminLoginResult(identity, admin.get());
    }

    @Override
    public LoginResult mfaVerify(MfaVerifyCommand command) {
        MfaLoginSupport mfaLoginSupport = mfaLoginSupportSupplier.get();
        if (mfaLoginSupport == null) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_CAPABILITY_UNAVAILABLE,
                    "MFA/TOTP verification capability is unavailable.");
        }
        return mfaLoginSupport.verify(command);
    }

    // ==================== Internals ====================

    /** What the right password of a platform administrator gets: never an access token. */
    private LoginResult buildPlatformAdminLoginResult(IdentityRecord identity, PlatformAdminRecord admin) {
        if (identity.passwordMustChange()) {
            log.info("[AuthFlow][A4] platform admin login blocked — password must change: identity={}",
                    identity.id());
            return new LoginResult(
                    LoginStatus.PASSWORD_MUST_CHANGE,
                    null, null, null,
                    identity.id(), identity.username(), identity.email(),
                    null, List.of(), List.of(),
                    true, false);
        }

        if (!admin.mfaEnabled()) {
            log.warn("[AuthFlow][A1] platform admin login rejected — MFA is not bound: identity={}, adminId={}",
                    identity.id(), admin.adminId());
            throw new AuthFlowException(
                    AuthFlowException.CODE_MFA_SETUP_REQUIRED,
                    "Platform administrator MFA setup is required.");
        }

        log.info("[AuthFlow][A1] MFA required for admin: identity={}, adminId={}",
                identity.id(), admin.adminId());
        String challengeToken = jwtIssuerCapability.issuePlatformMfaChallengeToken(
                new JwtIssuerCapability.PlatformMfaChallengeTokenRequest(
                        admin.adminId(),
                        identity.id(),
                        identity.email(),
                        identity.username(),
                        admin.adminRole(),
                        identity.tokenVersion()));
        return new LoginResult(
                LoginStatus.MFA_REQUIRED,
                null,
                jwtIssuerCapability.getIdentityTokenExpirationSeconds(),
                challengeToken,
                identity.id(), identity.username(), identity.email(),
                null, List.of(), List.of(),
                false, true);
    }

    private IdentityRecord namedIdentity(LoginCommand command) {
        if (command == null || command.loginId() == null || command.loginId().isBlank()) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_INVALID_CREDENTIALS, "loginId is required");
        }
        IdentityRecord identity = identityAccountCapability.findIdentityByEmail(command.loginId())
                .orElseThrow(() -> {
                    log.warn("[AuthFlow] login failed — identity not found: {}", redactedLoginId(command.loginId()));
                    return invalidCredentials();
                });
        if (IDENTITY_STATUS_PENDING_SETUP.equals(identity.status())) {
            log.warn("[AuthFlow] login failed — identity pending setup: {}", redactedLoginId(command.loginId()));
            throw new AuthFlowException(
                    AuthFlowException.CODE_PENDING_SETUP,
                    "Account setup is pending. Use the dedicated setup flow.");
        }
        return identity;
    }

    private static void requireActive(IdentityRecord identity, LoginCommand command) {
        if (!IDENTITY_STATUS_ACTIVE.equals(identity.status())) {
            log.warn("[AuthFlow] login failed — identity not active: {} (status={})",
                    redactedLoginId(command.loginId()), identity.status());
            throw new AuthFlowException(
                    AuthFlowException.CODE_ACCOUNT_DISABLED,
                    "Account is disabled. Please contact the administrator.");
        }
    }

    private boolean passwordMatches(LoginCommand command, IdentityRecord identity) {
        return command.password() != null && identity.passwordHash() != null
                && passwordCapability.verify(command.password(), identity.passwordHash());
    }

    private static AuthFlowException invalidCredentials() {
        return new AuthFlowException(
                AuthFlowException.CODE_INVALID_CREDENTIALS, "Invalid credentials");
    }

    /** The refusal of both steps of the platform login while too many failures lock it. */
    static AuthFlowException platformLoginLocked(Long identityId) {
        log.warn("[AuthFlow] platform login refused — locked after failed logins: identity={}", identityId);
        return new AuthFlowException(
                AuthFlowException.CODE_ACCOUNT_LOCKED,
                "Too many failed logins. Please try again later.");
    }

    static String redactedLoginId(String loginId) {
        if (loginId == null || loginId.isBlank()) {
            return "<blank>";
        }
        String value = loginId.trim();
        int at = value.indexOf('@');
        if (at > 0) {
            String local = value.substring(0, at);
            String domain = value.substring(at + 1);
            String visibleLocal = local.substring(0, 1);
            String visibleDomain = domain.isBlank() ? "" : domain.substring(0, 1);
            return visibleLocal + "***@" + visibleDomain + "***";
        }
        return value.substring(0, 1) + "***";
    }
}
