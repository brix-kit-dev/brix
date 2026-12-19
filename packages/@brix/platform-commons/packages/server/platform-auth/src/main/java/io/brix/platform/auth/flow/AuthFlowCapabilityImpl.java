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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.brix.platform.auth.internal.RbacResolver;
import io.brix.platform.auth.ticket.ContextSelectionTicketService;
import io.brix.platform.auth.ticket.ContextSelectionTicketService.InvalidTicketException;
import io.runtime.sdk.capability.AuthFlowCapability;
import io.runtime.sdk.capability.AuthFlowCapability.AuthFlowException;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.IdentityRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAdminRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginDecision;
import io.runtime.sdk.capability.TenantAccessCapability;
import io.runtime.sdk.capability.TenantAccessCapability.TenantMembershipRecord;
import io.runtime.sdk.capability.TenantAccessCapability.TenantPrincipalRecord;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.PasswordCapability;
import io.runtime.sdk.capability.RefreshTokenCapability;
import io.runtime.sdk.capability.TenantCapability;
import io.runtime.sdk.capability.registry.Capability;
import io.runtime.sdk.capability.registry.CapabilityLevel;

/**
 * <h2>Auth Flow Capability — Default Multi-Tenant Implementation</h2>
 *
 * <p>Layer 2C platform binding for the {@link AuthFlowCapability} contract.
 * Migrates the multi-tenant login orchestration that previously lived inside
 * the plugin-side {@code AuthServiceImpl} (D2 step of v3.2.0 architecture
 * remediation).</p>
 *
 * <h3>Status Decision Matrix</h3>
 * <ul>
 *   <li>0 active associations → {@link AuthFlowException#CODE_NO_TENANT_ASSOCIATION}</li>
 *   <li>1 association (B or C) → auto-select → {@link LoginStatus#COMPLETE}</li>
 *   <li>≥2 associations → issue Identity Token + tenant list → {@link LoginStatus#SELECT_TENANT}</li>
 * </ul>
 *
 * <h3>Dependencies</h3>
 * <ul>
 *   <li>{@link IdentityAccountCapability} — global identity credential and platform-admin state</li>
 *   <li>{@link TenantAccessCapability} — tenant membership and principalship access state</li>
 *   <li>{@link PasswordCapability} — BCrypt verification</li>
 *   <li>{@link JwtIssuerCapability} — token signing</li>
 *   <li>{@link RbacResolver} (optional internal SPI) — fallback to membership type if absent</li>
 * </ul>
 *
 * @since 3.2.0
 */
@Capability(
    type = AuthFlowCapability.class,
    name = "platform-auth-flow",
    description = "Platform-managed multi-tenant authentication flow capability.",
    level = CapabilityLevel.CORE,
    aliases = {"authFlow", "AuthFlowCapability"}
)
public class AuthFlowCapabilityImpl implements AuthFlowCapability {

    private static final Logger log = LoggerFactory.getLogger(AuthFlowCapabilityImpl.class);

    private static final String IDENTITY_STATUS_ACTIVE = "ACTIVE";
    private static final String IDENTITY_STATUS_PENDING_SETUP = "PENDING_SETUP";
    private static final String ROLE_TYPE_ACTOR = "actor";
    private static final String ROLE_TYPE_SUBJECT = "subject";

    private final IdentityAccountCapability identityAccountCapability;
    private final TenantAccessCapability tenantAccessCapability;
    private final PasswordCapability passwordCapability;
    private final JwtIssuerCapability jwtIssuerCapability;
    private final RbacResolver rbacResolver;
    /** A2: optional — when absent, refresh token rotation is unavailable. */
    private final RefreshTokenCapability refreshTokenCapability;
        private final Supplier<MfaLoginSupport> mfaLoginSupportSupplier;
        private final PlatformLoginLockoutProperties lockoutProperties;
        private final ContextSelectionTicketService contextSelectionTicketService;
        private final TenantCapability tenantCapability;

    public AuthFlowCapabilityImpl(IdentityAccountCapability identityAccountCapability,
                                  TenantAccessCapability tenantAccessCapability,
                                  PasswordCapability passwordCapability,
                                  JwtIssuerCapability jwtIssuerCapability,
                                  RbacResolver rbacResolver) {
        this(identityAccountCapability, tenantAccessCapability, passwordCapability, jwtIssuerCapability, rbacResolver, null);
    }

    public AuthFlowCapabilityImpl(IdentityAccountCapability identityAccountCapability,
                                  TenantAccessCapability tenantAccessCapability,
                                  PasswordCapability passwordCapability,
                                  JwtIssuerCapability jwtIssuerCapability,
                                  RbacResolver rbacResolver,
                                  RefreshTokenCapability refreshTokenCapability) {
        this(identityAccountCapability, tenantAccessCapability, passwordCapability, jwtIssuerCapability, rbacResolver,
                refreshTokenCapability, () -> null);
    }

    public AuthFlowCapabilityImpl(IdentityAccountCapability identityAccountCapability,
                                  TenantAccessCapability tenantAccessCapability,
                                  PasswordCapability passwordCapability,
                                  JwtIssuerCapability jwtIssuerCapability,
                                  RbacResolver rbacResolver,
                                  RefreshTokenCapability refreshTokenCapability,
                                  Supplier<MfaLoginSupport> mfaLoginSupportSupplier) {
        this(identityAccountCapability, tenantAccessCapability, passwordCapability, jwtIssuerCapability, rbacResolver,
                refreshTokenCapability, mfaLoginSupportSupplier, new PlatformLoginLockoutProperties());
    }

    public AuthFlowCapabilityImpl(IdentityAccountCapability identityAccountCapability,
                                  TenantAccessCapability tenantAccessCapability,
                                  PasswordCapability passwordCapability,
                                  JwtIssuerCapability jwtIssuerCapability,
                                  RbacResolver rbacResolver,
                                  RefreshTokenCapability refreshTokenCapability,
                                  Supplier<MfaLoginSupport> mfaLoginSupportSupplier,
                                  PlatformLoginLockoutProperties lockoutProperties) {
        this(identityAccountCapability, tenantAccessCapability, passwordCapability, jwtIssuerCapability, rbacResolver,
                refreshTokenCapability, mfaLoginSupportSupplier, lockoutProperties, null, null);
    }

    public AuthFlowCapabilityImpl(IdentityAccountCapability identityAccountCapability,
                                  TenantAccessCapability tenantAccessCapability,
                                  PasswordCapability passwordCapability,
                                  JwtIssuerCapability jwtIssuerCapability,
                                  RbacResolver rbacResolver,
                                  RefreshTokenCapability refreshTokenCapability,
                                  Supplier<MfaLoginSupport> mfaLoginSupportSupplier,
                                  PlatformLoginLockoutProperties lockoutProperties,
                                  ContextSelectionTicketService contextSelectionTicketService,
                                  TenantCapability tenantCapability) {
        this.identityAccountCapability = identityAccountCapability;
        this.tenantAccessCapability = tenantAccessCapability;
        this.passwordCapability = passwordCapability;
        this.jwtIssuerCapability = jwtIssuerCapability;
        this.rbacResolver = rbacResolver;
        this.refreshTokenCapability = refreshTokenCapability;
        this.mfaLoginSupportSupplier = mfaLoginSupportSupplier != null ? mfaLoginSupportSupplier : () -> null;
        this.lockoutProperties = lockoutProperties != null ? lockoutProperties : new PlatformLoginLockoutProperties();
        this.contextSelectionTicketService = contextSelectionTicketService;
        this.tenantCapability = tenantCapability;
    }

    // ==================== AuthFlowCapability ====================

    @Override
    public LoginResult login(LoginCommand command) {
        IdentityRecord identity = authenticateIdentity(command);

        List<TenantMembershipRecord> memberships =
                tenantAccessCapability.getActiveMemberships(identity.id());
        List<TenantPrincipalRecord> principalships =
                tenantAccessCapability.getActivePrincipalships(identity.id());

        int total = memberships.size() + principalships.size();

        if (total == 0) {
            log.warn("[AuthFlow] login — no active tenant associations: identity={} ({})",
                    identity.id(), command.loginId());
            throw new AuthFlowException(
                    AuthFlowException.CODE_NO_TENANT_ASSOCIATION,
                    "No active tenant associations. Please contact the administrator.");
        }

        if (total == 1) {
            if (!memberships.isEmpty()) {
                TenantMembershipRecord m = memberships.get(0);
                tenantAccessCapability.touchMemberAccess(m.memberId());
                log.info("[AuthFlow] auto-select actor: identity={}, tenant={}",
                        identity.id(), m.tenantId());
                return buildActorLoginResult(identity, m);
            }
            TenantPrincipalRecord p = principalships.get(0);
            tenantAccessCapability.touchPrincipalAccess(p.principalId());
            log.info("[AuthFlow] auto-select subject: identity={}, tenant={}",
                    identity.id(), p.tenantId());
            return buildSubjectLoginResult(identity, p);
        }

        // ≥2 associations → SELECT_TENANT
        String identityTokenJti = UUID.randomUUID().toString();
        String identityToken = jwtIssuerCapability.issueIdentityToken(
                new JwtIssuerCapability.IdentityTokenRequest(
                        identity.id(), identity.email(), identity.username(), identity.tokenVersion(),
                        identityTokenJti));
        List<TenantOption> tenantOptions = buildTenantOptions(
                memberships, principalships, identity.id(), identityTokenJti);
        log.info("[AuthFlow] SELECT_TENANT: identity={}, tenants={}", identity.id(), total);

        return new LoginResult(
                LoginStatus.SELECT_TENANT,
                /* accessToken */ null,
                /* refreshToken */ null,
                /* expiresIn */ 0L,
                /* identityToken */ identityToken,
                /* tenantOptions */ tenantOptions,
                /* identityId */ identity.id(),
                /* displayName */ null,
                /* email */ identity.email(),
                /* primaryRole */ null,
                /* roles */ Collections.emptyList(),
                /* permissions */ Collections.emptyList(),
                /* mustChangePassword */ identity.passwordMustChange(),
                /* mfaRequired */ false);
    }

    @Override
    @Deprecated(since = "3.2.0", forRemoval = true)
    public LoginResult loginActor(LoginCommand command) {
        IdentityRecord identity = authenticateIdentity(command);
        List<TenantMembershipRecord> memberships =
                tenantAccessCapability.getActiveMemberships(identity.id());
        if (memberships.isEmpty()) {
            String identityTokenJti = UUID.randomUUID().toString();
            String identityToken = jwtIssuerCapability.issueIdentityToken(
                    new JwtIssuerCapability.IdentityTokenRequest(
                            identity.id(), identity.email(), identity.username(), identity.tokenVersion(),
                            identityTokenJti));
            return new LoginResult(
                    LoginStatus.SELECT_TENANT,
                    null, null, 0L, identityToken,
                    List.of(),
                    identity.id(), null, identity.email(), null,
                    Collections.emptyList(), Collections.emptyList(),
                    identity.passwordMustChange(), false);
        }
        if (memberships.size() == 1) {
            TenantMembershipRecord membership = memberships.get(0);
            tenantAccessCapability.touchMemberAccess(membership.memberId());
            return buildActorLoginResult(identity, membership);
        }
        String identityTokenJti = UUID.randomUUID().toString();
        String identityToken = jwtIssuerCapability.issueIdentityToken(
                new JwtIssuerCapability.IdentityTokenRequest(
                        identity.id(), identity.email(), identity.username(), identity.tokenVersion(),
                        identityTokenJti));
        return new LoginResult(
                LoginStatus.SELECT_TENANT,
                null, null, 0L, identityToken,
                buildTenantOptions(memberships, List.of(), identity.id(), identityTokenJti),
                identity.id(), null, identity.email(), null,
                Collections.emptyList(), Collections.emptyList(),
                identity.passwordMustChange(), false);
    }

    @Override
    public LoginResult loginSubject(LoginCommand command) {
        IdentityRecord identity = authenticateIdentity(command);
        Long currentTenantId = currentTenantIdForSubjectLogin();
        TenantPrincipalRecord principal = tenantAccessCapability
                .findPrincipalship(identity.id(), currentTenantId)
                .orElseThrow(() -> new AuthFlowException(
                        AuthFlowException.CODE_NO_TENANT_ASSOCIATION,
                        "No active Subject context in the current tenant."));
        tenantAccessCapability.touchPrincipalAccess(principal.principalId());
        return buildSubjectLoginResult(identity, principal);
    }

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
    public LoginResult selectTenant(Long identityId, SelectTenantCommand command) {
        if (identityId == null) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_IDENTITY_NOT_FOUND, "identityId is required");
        }
        if (command == null || command.tenantId() == null) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_TENANT_ACCESS_DENIED, "tenantId is required");
        }

        // Reload identity to re-surface passwordMustChange (Identity Token does not carry it).
        IdentityRecord identity = identityAccountCapability.findIdentityById(identityId)
                .orElseThrow(() -> new AuthFlowException(
                        AuthFlowException.CODE_IDENTITY_NOT_FOUND, "Identity not found"));

        Long targetTenantId = command.tenantId();

        Optional<TenantMembershipRecord> mOpt =
                tenantAccessCapability.findMembership(identityId, targetTenantId);
        if (mOpt.isPresent()) {
            TenantMembershipRecord m = mOpt.get();
            tenantAccessCapability.touchMemberAccess(m.memberId());
            return buildActorLoginResult(identity, m);
        }

        Optional<TenantPrincipalRecord> pOpt =
                tenantAccessCapability.findPrincipalship(identityId, targetTenantId);
        if (pOpt.isPresent()) {
            TenantPrincipalRecord p = pOpt.get();
            tenantAccessCapability.touchPrincipalAccess(p.principalId());
            return buildSubjectLoginResult(identity, p);
        }

        log.warn("[AuthFlow] selectTenant denied — identity={}, tenant={}",
                identityId, targetTenantId);
        throw new AuthFlowException(
                AuthFlowException.CODE_TENANT_ACCESS_DENIED,
                "You do not have access to the selected tenant");
    }

    @Override
    public LoginResult selectContext(Long identityId, SelectContextCommand command) {
        if (contextSelectionTicketService == null) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_CAPABILITY_UNAVAILABLE,
                    "Context selection ticket capability is unavailable.");
        }
        try {
            ContextSelectionTicketService.Selection selection =
                    contextSelectionTicketService.consume(
                            command == null ? null : command.selectionTicket(),
                            identityId,
                            command == null ? null : command.identityTokenJti());
            IdentityRecord identity = identityAccountCapability.findIdentityById(identityId)
                    .orElseThrow(() -> new AuthFlowException(
                            AuthFlowException.CODE_IDENTITY_NOT_FOUND, "Identity not found"));
            if (ROLE_TYPE_ACTOR.equals(selection.roleType())) {
                TenantMembershipRecord membership = tenantAccessCapability
                        .findMembership(identityId, selection.tenantId())
                        .filter(m -> selection.refId().equals(m.memberId()))
                        .filter(m -> selection.contextId().equals(m.contextId()))
                        .orElseThrow(() -> new AuthFlowException(
                                AuthFlowException.CODE_TENANT_ACCESS_DENIED,
                                "Actor context is no longer available."));
                tenantAccessCapability.touchMemberAccess(membership.memberId());
                return buildActorLoginResult(identity, membership);
            }
            if (ROLE_TYPE_SUBJECT.equals(selection.roleType())) {
                TenantPrincipalRecord principal = tenantAccessCapability
                        .findPrincipalship(identityId, selection.tenantId())
                        .filter(p -> selection.refId().equals(p.principalId()))
                        .filter(p -> selection.contextId().equals(p.contextId()))
                        .orElseThrow(() -> new AuthFlowException(
                                AuthFlowException.CODE_TENANT_ACCESS_DENIED,
                                "Subject context is no longer available."));
                tenantAccessCapability.touchPrincipalAccess(principal.principalId());
                return buildSubjectLoginResult(identity, principal);
            }
            throw new AuthFlowException(
                    AuthFlowException.CODE_CONTEXT_SELECTION_TICKET_INVALID,
                    "Context selection ticket is invalid.");
        } catch (InvalidTicketException e) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_CONTEXT_SELECTION_TICKET_INVALID,
                    e.getMessage(), e);
        }
    }

    @Override
    public LoginResult refreshToken(RefreshCommand command) {
        if (command == null || command.refreshToken() == null || command.refreshToken().isBlank()) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_INVALID_REFRESH_TOKEN, "refreshToken is required");
        }
        if (refreshTokenCapability == null) {
            log.warn("[AuthFlow] RefreshTokenCapability not available — cannot rotate refresh token");
            throw new AuthFlowException(
                    AuthFlowException.CODE_INVALID_REFRESH_TOKEN,
                    "Refresh token rotation is not available — please re-authenticate");
        }
        // A2: validate and rotate
        RefreshTokenCapability.RotatedToken rotated =
                refreshTokenCapability.validateAndRotate(command.refreshToken())
                        .orElseThrow(() -> {
                            log.warn("[AuthFlow] refresh token invalid or expired");
                            return new AuthFlowException(
                                    AuthFlowException.CODE_INVALID_REFRESH_TOKEN,
                                    "Refresh token is invalid, expired, or already used");
                        });

        // Re-issue access token for the identity
        IdentityRecord identity = identityAccountCapability.findIdentityById(rotated.identityId())
                .orElseThrow(() -> new AuthFlowException(
                        AuthFlowException.CODE_IDENTITY_NOT_FOUND, "Identity not found"));

        if (rotated.adminId() != null) {
            // Refresh for a platform admin session
            PlatformAdminRecord admin = identityAccountCapability
                    .findActivePlatformAdmin(identity.id())
                    .orElseThrow(() -> new AuthFlowException(
                            AuthFlowException.CODE_ACCOUNT_DISABLED,
                            "Platform admin account is no longer active"));
            return buildPlatformAdminLoginResult(identity, admin);
        }

        // For tenant member/principal refresh, re-authenticate requires tenant selection.
        // Return a SELECT_TENANT flow token so the client can re-select tenant.
        String identityToken = jwtIssuerCapability.issueIdentityToken(
                new JwtIssuerCapability.IdentityTokenRequest(
                        identity.id(), identity.email(), identity.username(), identity.tokenVersion()));
        return new LoginResult(
                LoginStatus.SELECT_TENANT,
                null, rotated.newTokenId(),
                jwtIssuerCapability.getIdentityTokenExpirationSeconds(),
                identityToken,
                null,
                identity.id(), null, identity.email(),
                null,
                Collections.emptyList(), Collections.emptyList(),
                identity.passwordMustChange(), false);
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

    @Override
    public void changePassword(ChangePasswordCommand command) {
        // S3 — 实现以下顺序：
        //   1. 加载身份、验证 ACTIVE
        //   2. 验证旧密码与 password_hash 匹配
        //   3. 检查新密码策略及"与旧不同"约束
        //   4. 调用 IdentityAccountCapability.updatePasswordHash() 写入新哈希并清除必须改密标志
        if (command == null || command.identityId() == null) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_IDENTITY_NOT_FOUND, "identityId is required");
        }
        String oldPassword = command.oldPassword();
        String newPassword = command.newPassword();
        if (oldPassword == null || oldPassword.isBlank()) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_OLD_PASSWORD_MISMATCH, "oldPassword is required");
        }
        if (newPassword == null || newPassword.length() < 8 || newPassword.length() > 128) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_PASSWORD_POLICY_VIOLATION,
                    "New password must be between 8 and 128 characters");
        }
        if (newPassword.equals(oldPassword)) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_PASSWORD_POLICY_VIOLATION,
                    "New password must differ from the old one");
        }

        IdentityRecord identity = identityAccountCapability.findIdentityById(command.identityId())
                .orElseThrow(() -> new AuthFlowException(
                        AuthFlowException.CODE_IDENTITY_NOT_FOUND, "Identity not found"));

        if (!IDENTITY_STATUS_ACTIVE.equals(identity.status())) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_ACCOUNT_DISABLED,
                    "Account is disabled. Please contact the administrator.");
        }

        if (identity.passwordHash() == null
                || !passwordCapability.verify(oldPassword, identity.passwordHash())) {
            log.warn("[AuthFlow] changePassword failed — oldPassword mismatch: identity={}",
                    identity.id());
            throw new AuthFlowException(
                    AuthFlowException.CODE_OLD_PASSWORD_MISMATCH, "Old password does not match");
        }

        String newHash = passwordCapability.hash(newPassword);
        identityAccountCapability.updatePasswordHash(identity.id(), newHash);
        // A3: increment token_version so all existing JWTs become invalid immediately.
        identityAccountCapability.incrementTokenVersion(identity.id());
        // A2: revoke all persistent refresh tokens for this identity.
        if (refreshTokenCapability != null) {
            refreshTokenCapability.revokeAllByIdentityId(identity.id());
        }
        log.info("[AuthFlow] password changed and tokens invalidated: identity={}", identity.id());
    }

    // ==================== Internals — token issuance ====================

    private LoginResult buildActorLoginResult(IdentityRecord identity, TenantMembershipRecord m) {
        // A4: block access if password must be changed — issue a short-lived
        // identity token so the client can authenticate the change-password call
        // (mirrors the MFA pattern below; without this the client has no token to
        // present to /api/auth/change-password and the bootstrap flow deadlocks).
        if (identity.passwordMustChange()) {
            log.info("[AuthFlow][A4] actor login blocked — password must change: identity={}",
                    identity.id());
            String pwdChangeToken = jwtIssuerCapability.issueIdentityToken(
                    new JwtIssuerCapability.IdentityTokenRequest(
                            identity.id(), identity.email(), identity.username(), identity.tokenVersion()));
            return new LoginResult(
                    LoginStatus.PASSWORD_MUST_CHANGE,
                    null, null,
                    jwtIssuerCapability.getIdentityTokenExpirationSeconds(),
                    pwdChangeToken, null,
                    identity.id(), null, identity.email(),
                    null, Collections.emptyList(), Collections.emptyList(),
                    true, false);
        }

        String identityIdStr = String.valueOf(identity.id());
        String tenantIdStr = String.valueOf(m.tenantId());

        List<String> roles = resolveRoles(identityIdStr, tenantIdStr);
        if (roles.isEmpty()) {
            roles = List.of(m.memberType());
        }
        List<String> permissions = resolvePermissions(identityIdStr, tenantIdStr);

        String accessToken = jwtIssuerCapability.issueActorAccessToken(
                new JwtIssuerCapability.ActorTokenRequest(
                        identity.id(),
                        identity.email(),
                        identity.username(),
                        m.tenantId(),
                        m.memberId(),
                        m.memberType(),
                        roles,
                        permissions,
                        identity.tokenVersion(),
                        m.contextId(),
                        m.authzVersion()
                ));

        // A2: persist refresh token so it can be revoked on password change.
        String refreshToken = UUID.randomUUID().toString();
        if (refreshTokenCapability != null) {
            refreshTokenCapability.store(refreshToken, identity.id(), null,
                    jwtIssuerCapability.getAccessTokenExpirationSeconds() * 24); // ~1 day refresh
        }

        return new LoginResult(
                LoginStatus.COMPLETE,
                accessToken,
                refreshToken,
                jwtIssuerCapability.getAccessTokenExpirationSeconds(),
                /* identityToken */ null,
                /* tenantOptions */ null,
                identity.id(),
                /* displayName */ null,
                identity.email(),
                roles.get(0),
                roles,
                permissions,
                identity.passwordMustChange(),
                /* mfaRequired */ false);
    }

    /**
     * S3 — 构造平台管理员登录结果（无租户上下文）。
     */
    private LoginResult buildPlatformAdminLoginResult(IdentityRecord identity,
                                                                                                          PlatformAdminRecord admin) {
        // A4: block access if password must be changed — issue a short-lived
        // identity token so the client can authenticate the change-password call
        // (mirrors the MFA pattern below; used by setup/reset flows that require
        // password rotation before issuing a full access token).
        if (identity.passwordMustChange()) {
            log.info("[AuthFlow][A4] platform admin login blocked — password must change: identity={}",
                    identity.id());
            String pwdChangeToken = jwtIssuerCapability.issueIdentityToken(
                    new JwtIssuerCapability.IdentityTokenRequest(
                            identity.id(), identity.email(), identity.username(), identity.tokenVersion()));
            return new LoginResult(
                    LoginStatus.PASSWORD_MUST_CHANGE,
                    null, null,
                    jwtIssuerCapability.getIdentityTokenExpirationSeconds(),
                    pwdChangeToken, null,
                    identity.id(), identity.username(), identity.email(),
                    null, Collections.emptyList(), Collections.emptyList(),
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
                null, null,
                jwtIssuerCapability.getIdentityTokenExpirationSeconds(),
                challengeToken, null,
                identity.id(), identity.username(), identity.email(),
                null, Collections.emptyList(), Collections.emptyList(),
                false, true);

    }

    private LoginResult buildSubjectLoginResult(IdentityRecord identity, TenantPrincipalRecord p) {
        // A4: block access if password must be changed — issue a short-lived
        // identity token so the client can authenticate the change-password call
        // (mirrors the MFA pattern; without this the change-password endpoint is unreachable).
        if (identity.passwordMustChange()) {
            log.info("[AuthFlow][A4] subject login blocked — password must change: identity={}",
                    identity.id());
            String pwdChangeToken = jwtIssuerCapability.issueIdentityToken(
                    new JwtIssuerCapability.IdentityTokenRequest(
                            identity.id(), identity.email(), identity.username(), identity.tokenVersion()));
            return new LoginResult(
                    LoginStatus.PASSWORD_MUST_CHANGE,
                    null, null,
                    jwtIssuerCapability.getIdentityTokenExpirationSeconds(),
                    pwdChangeToken, null,
                    identity.id(), null, identity.email(),
                    null, Collections.emptyList(), Collections.emptyList(),
                    true, false);
        }

        // A3: embed per-user token version in JWT.
        String accessToken = jwtIssuerCapability.issueSubjectAccessToken(
                new JwtIssuerCapability.SubjectTokenRequest(
                        identity.id(),
                        identity.email(),
                        identity.username(),
                        p.tenantId(),
                        p.principalId(),
                        p.principalType(),
                        p.displayName(),
                        identity.tokenVersion(),
                        p.contextId(),
                        p.authzVersion()
                ));

        // A2: persist refresh token.
        String refreshToken = UUID.randomUUID().toString();
        if (refreshTokenCapability != null) {
            refreshTokenCapability.store(refreshToken, identity.id(), null,
                    jwtIssuerCapability.getAccessTokenExpirationSeconds() * 24);
        }

        String primaryRole = p.principalType();

        return new LoginResult(
                LoginStatus.COMPLETE,
                accessToken,
                refreshToken,
                jwtIssuerCapability.getAccessTokenExpirationSeconds(),
                /* identityToken */ null,
                /* tenantOptions */ null,
                identity.id(),
                p.displayName(),
                identity.email(),
                primaryRole,
                List.of(primaryRole),
                Collections.emptyList(),
                false, // passwordMustChange gated above
                /* mfaRequired */ false);
    }

    /**
     * The active identity that a login names and whose password it gives. Failures here are not counted, and the lock of
     * the platform console's own login does not matter; {@link #loginPlatformAdmin(LoginCommand)} sees to both itself.
     *
     * @param command login command
     * @return active identity whose password matched
     * @throws AuthFlowException when credentials are invalid or the identity is not active
     */
    private IdentityRecord authenticateIdentity(LoginCommand command) {
        IdentityRecord identity = namedIdentity(command);
        requireActive(identity, command);
        if (!passwordMatches(command, identity)) {
            log.warn("[AuthFlow] login failed — wrong password: {}", redactedLoginId(command.loginId()));
            throw invalidCredentials();
        }
        return identity;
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

    private List<String> resolveRoles(String identityId, String tenantId) {
        if (rbacResolver == null) {
            return Collections.emptyList();
        }
        try {
            List<String> roles = rbacResolver.findRoles(identityId, tenantId);
            return roles != null ? roles : Collections.emptyList();
        } catch (RuntimeException e) {
            log.warn("[AuthFlow] RbacResolver.findRoles failed — falling back to empty list ({})",
                    e.getMessage());
            return Collections.emptyList();
        }
    }

    private List<String> resolvePermissions(String identityId, String tenantId) {
        if (rbacResolver == null) {
            return Collections.emptyList();
        }
        try {
            List<String> perms = rbacResolver.findPermissions(identityId, tenantId);
            return perms != null ? perms : Collections.emptyList();
        } catch (RuntimeException e) {
            log.warn("[AuthFlow] RbacResolver.findPermissions failed — falling back to empty list ({})",
                    e.getMessage());
            return Collections.emptyList();
        }
    }

    private Long currentTenantIdForSubjectLogin() {
        if (tenantCapability == null) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_CAPABILITY_UNAVAILABLE,
                    "Tenant capability is required for Subject login.");
        }
        String tenantId = tenantCapability.resolveTenantId()
                .orElseThrow(() -> new AuthFlowException(
                        AuthFlowException.CODE_NO_TENANT_ASSOCIATION,
                        "Subject login requires current tenant context."));
        try {
            return Long.parseLong(tenantId);
        } catch (NumberFormatException e) {
            throw new AuthFlowException(
                    AuthFlowException.CODE_TENANT_ACCESS_DENIED,
                    "Current tenant context is invalid.", e);
        }
    }

    private List<TenantOption> buildTenantOptions(List<TenantMembershipRecord> memberships,
                                                  List<TenantPrincipalRecord> principalships,
                                                  Long identityId,
                                                  String identityTokenJti) {
        List<TenantOption> options = new ArrayList<>(memberships.size() + principalships.size());
        for (TenantMembershipRecord m : memberships) {
            options.add(new TenantOption(
                    m.tenantId(),
                    m.tenantCode(),
                    m.tenantName(),
                    ROLE_TYPE_ACTOR,
                    m.memberType(),
                    /* lastAccessAt */ null,
                    issueSelectionTicket(identityId, identityTokenJti, ROLE_TYPE_ACTOR,
                            m.tenantId(), m.memberId(), m.contextId())));
        }
        for (TenantPrincipalRecord p : principalships) {
            options.add(new TenantOption(
                    p.tenantId(),
                    p.tenantCode(),
                    p.tenantName(),
                    ROLE_TYPE_SUBJECT,
                    p.principalType(),
                    p.lastAccessAt() != null ? p.lastAccessAt().toString() : null,
                    issueSelectionTicket(identityId, identityTokenJti, ROLE_TYPE_SUBJECT,
                            p.tenantId(), p.principalId(), p.contextId())));
        }
        return options;
    }

    private String issueSelectionTicket(Long identityId, String identityTokenJti, String roleType,
                                        Long tenantId, Long refId, String contextId) {
        if (contextSelectionTicketService == null) {
            return null;
        }
        return contextSelectionTicketService.issue(
                identityId, identityTokenJti, roleType, tenantId, refId, contextId);
    }
}
