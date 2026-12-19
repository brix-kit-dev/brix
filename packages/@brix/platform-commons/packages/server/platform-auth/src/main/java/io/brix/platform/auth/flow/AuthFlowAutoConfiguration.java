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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.brix.platform.auth.internal.RbacResolver;
import io.brix.platform.auth.jwt.JwtIssuerAutoConfiguration;
import io.brix.platform.auth.jwt.JwtValidator;
import io.brix.platform.auth.password.PasswordCapabilityAutoConfiguration;
import io.brix.platform.auth.ticket.ContextSelectionTicketService;
import io.runtime.sdk.capability.AuthFlowCapability;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.PasswordCapability;
import io.runtime.sdk.capability.RefreshTokenCapability;
import io.runtime.sdk.capability.TenantCapability;
import io.runtime.sdk.capability.TenantAccessCapability;

/**
 * Auto-configuration that exposes the {@link AuthFlowCapability} contract
 * backed by {@link AuthFlowCapabilityImpl}.
 *
 * <p>Activates only when the host has both platform-identity and
 * platform-tenant split providers on the classpath. Required narrow capability
 * beans are constructor-injected and therefore fail fast when missing.</p>
 *
 * @since 3.2.0
 */
@AutoConfiguration(after = { JwtIssuerAutoConfiguration.class, PasswordCapabilityAutoConfiguration.class })
@AutoConfigureAfter(name = {
        // Ordering hints only — class names are loose so we don't hard-link modules.
        "io.brix.platform.identity.config.PlatformIdentityAutoConfiguration",
        "io.brix.platform.tenant.config.TenantAutoConfiguration"
})
// Classpath gate: only activate when the identity and tenant split providers
// are on the classpath. Bean wiring remains fail-fast if either narrow
// capability is absent.
// @ConditionalOnClass is evaluated at config-class registration time and is reliable;
// @ConditionalOnBean is unreliable for sibling auto-configurations because the
// OnBeanCondition may run before sibling @Bean methods have populated the BeanFactory,
// even when @AutoConfigureAfter ordering is honored. The PasswordCapability and
// JwtIssuerCapability dependencies are produced by sibling configurations in this
// same jar and will fail-fast at bean autowiring time if absent — which is the
// desired behavior since they are mandatory for AuthFlow to function.
@ConditionalOnClass(name = {
        "io.brix.platform.identity.service.IdentityAccountCapabilityImpl",
        "io.brix.platform.tenant.service.TenantAccessCapabilityImpl"
})
@EnableConfigurationProperties(PlatformLoginLockoutProperties.class)
public class AuthFlowAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AuthFlowAutoConfiguration.class);

    /**
     * Registers the default {@link AuthFlowCapability} backed by
     * {@link AuthFlowCapabilityImpl}. Required dependencies
     * ({@link IdentityAccountCapability}, {@link TenantAccessCapability},
     * {@link PasswordCapability}, {@link JwtIssuerCapability}) are injected as
     * constructor parameters and will trigger a fail-fast
     * {@code NoSuchBeanDefinitionException} at autowiring time if absent.
     */
    @Bean
    @ConditionalOnMissingBean(AuthFlowCapability.class)
    public AuthFlowCapabilityImpl authFlowCapability(
            IdentityAccountCapability identityAccountCapability,
            TenantAccessCapability tenantAccessCapability,
            PasswordCapability passwordCapability,
            JwtIssuerCapability jwtIssuerCapability,
            ObjectProvider<RbacResolver> rbacResolverProvider,
                        ObjectProvider<RefreshTokenCapability> refreshTokenProvider,
                        ObjectProvider<MfaLoginSupport> mfaLoginSupportProvider,
            ObjectProvider<ContextSelectionTicketService> contextSelectionTicketProvider,
            ObjectProvider<TenantCapability> tenantCapabilityProvider,
            PlatformLoginLockoutProperties lockoutProperties) {
        RbacResolver resolver = rbacResolverProvider.getIfAvailable();
        RefreshTokenCapability refreshTokenCapability = refreshTokenProvider.getIfAvailable();
        ContextSelectionTicketService contextSelectionTicketService =
                contextSelectionTicketProvider.getIfAvailable();
        TenantCapability tenantCapability = tenantCapabilityProvider.getIfAvailable();
        log.info("Registering default AuthFlowCapability (multi-tenant) " +
                        "rbacResolver={}, refreshTokenCapability={}, contextSelectionTicket={}",
                resolver == null ? "ABSENT" : resolver.getClass().getSimpleName(),
                refreshTokenCapability == null ? "ABSENT (A2 disabled)" : refreshTokenCapability.getClass().getSimpleName(),
                contextSelectionTicketService == null ? "ABSENT" : contextSelectionTicketService.getClass().getSimpleName());
        return new AuthFlowCapabilityImpl(identityAccountCapability, tenantAccessCapability, passwordCapability,
                jwtIssuerCapability, resolver, refreshTokenCapability, mfaLoginSupportProvider::getIfAvailable,
                lockoutProperties, contextSelectionTicketService, tenantCapability);
    }

    /**
     * Completes platform administrators' TOTP login here, with the identity steps on the identity owner's
     * {@link IdentityAccountCapability} (standard-link plan L3.2). The challenge validator comes from the servlet
     * adapter; without it every verification fails as unavailable.
     *
     * @param identityAccountCapability the identity owner's capability
     * @param jwtIssuerCapability the token issuer
     * @param jwtValidatorProvider the challenge validator, if the Host has one
     * @param lockoutProperties how many failures lock the platform login, and for how long
     * @return the verification
     */
    @Bean
    @ConditionalOnMissingBean(MfaLoginSupport.class)
    public MfaLoginSupport platformAdminMfaVerification(
            IdentityAccountCapability identityAccountCapability,
            JwtIssuerCapability jwtIssuerCapability,
            ObjectProvider<JwtValidator> jwtValidatorProvider,
            PlatformLoginLockoutProperties lockoutProperties) {
        return new PlatformAdminMfaVerification(identityAccountCapability, jwtIssuerCapability,
                jwtValidatorProvider::getIfAvailable, lockoutProperties);
    }
}
