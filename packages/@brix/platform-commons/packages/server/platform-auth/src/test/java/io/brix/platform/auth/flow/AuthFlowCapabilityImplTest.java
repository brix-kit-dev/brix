package io.brix.platform.auth.flow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.runtime.sdk.capability.AuthFlowCapability.AuthFlowException;
import io.runtime.sdk.capability.AuthFlowCapability.LoginCommand;
import io.runtime.sdk.capability.AuthFlowCapability.LoginResult;
import io.runtime.sdk.capability.AuthFlowCapability.LoginStatus;
import io.runtime.sdk.capability.AuthFlowCapability.MfaVerifyCommand;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.IdentityRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAdminRecord;
import io.runtime.sdk.capability.TenantAccessCapability;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.PasswordCapability;
import io.runtime.sdk.capability.registry.Capability;
import io.runtime.sdk.capability.registry.CapabilityLevel;

class AuthFlowCapabilityImplTest {

    @Test
    void exposesRuntimeCapabilityMetadataForInternalContractBinding() {
        Capability capability = AuthFlowCapabilityImpl.class.getAnnotation(Capability.class);

        assertEquals(io.runtime.sdk.capability.AuthFlowCapability.class, capability.type());
        assertEquals("platform-auth-flow", capability.name());
        assertEquals(CapabilityLevel.CORE, capability.level());
    }

    @Test
    void autoConfigurationExposesAnnotatedImplementationTypeForRuntimeScanning() {
        Method factoryMethod = Arrays.stream(AuthFlowAutoConfiguration.class.getDeclaredMethods())
                .filter(method -> method.getName().equals("authFlowCapability"))
                .findFirst()
                .orElseThrow();

        assertEquals(AuthFlowCapabilityImpl.class, factoryMethod.getReturnType());
    }

    @Test
    void redactsLoginIdBeforeAuthFailureLogging() {
        assertEquals("a***@e***", AuthFlowCapabilityImpl.redactedLoginId("admin@example.invalid"));
        assertEquals("s***", AuthFlowCapabilityImpl.redactedLoginId("shiqiang"));
        assertEquals("<blank>", AuthFlowCapabilityImpl.redactedLoginId(" "));
        assertEquals("<blank>", AuthFlowCapabilityImpl.redactedLoginId(null));
    }

    @Test
    void pendingSetupIdentityCannotLoginThroughPlatformAuth() {
        IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
        TenantAccessCapability tenantAccessCapability = mock(TenantAccessCapability.class);
        PasswordCapability passwordCapability = mock(PasswordCapability.class);
        JwtIssuerCapability jwtIssuerCapability = mock(JwtIssuerCapability.class);
        AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                identityAccountCapability,
                tenantAccessCapability,
                passwordCapability,
                jwtIssuerCapability,
                null);

        when(identityAccountCapability.findIdentityByEmail("bootstrap@example.invalid"))
                .thenReturn(java.util.Optional.of(new IdentityRecord(
                        1L,
                        "bootstrap@example.invalid",
                        "Bootstrap Setup",
                        null,
                        "PENDING_SETUP",
                        false,
                        0L)));

        AuthFlowException ex = assertThrows(AuthFlowException.class,
                () -> authFlow.loginPlatformAdmin(
                        new LoginCommand("bootstrap@example.invalid", "anything", "127.0.0.1")));

        assertEquals(AuthFlowException.CODE_PENDING_SETUP, ex.getErrorCode());
        verify(passwordCapability, never()).verify(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void thePlatformLoginRefusesAnAccountThatIsNotActiveBeforeThePasswordIsChecked() {
        for (String status : java.util.List.of("DISABLED", "LOCKED")) {
            IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
            PasswordCapability passwordCapability = mock(PasswordCapability.class);
            AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                    identityAccountCapability,
                    mock(TenantAccessCapability.class),
                    passwordCapability,
                    mock(JwtIssuerCapability.class),
                    null);
            when(identityAccountCapability.findIdentityByEmail("admin@example.invalid"))
                    .thenReturn(java.util.Optional.of(new IdentityRecord(
                            1L, "admin@example.invalid", "Admin", "hash", status, false, 7L)));

            AuthFlowException ex = assertThrows(AuthFlowException.class,
                    () -> authFlow.loginPlatformAdmin(
                            new LoginCommand("admin@example.invalid", "password", "127.0.0.1")));

            assertEquals(AuthFlowException.CODE_ACCOUNT_DISABLED, ex.getErrorCode(), status);
            verify(passwordCapability, never()).verify(any(), any());
            verify(identityAccountCapability, never()).recordSuccessfulLogin(any(), any());
            verify(identityAccountCapability, never())
                    .recordFailedLogin(any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt(), any());
        }
    }

    @Test
    void activePlatformAdminReceivesMfaChallengeInsteadOfAccessToken() {
        IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
        TenantAccessCapability tenantAccessCapability = mock(TenantAccessCapability.class);
        PasswordCapability passwordCapability = mock(PasswordCapability.class);
        JwtIssuerCapability jwtIssuerCapability = mock(JwtIssuerCapability.class);
        AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                identityAccountCapability,
                tenantAccessCapability,
                passwordCapability,
                jwtIssuerCapability,
                null);

        when(identityAccountCapability.findIdentityByEmail("admin@example.invalid"))
                .thenReturn(java.util.Optional.of(new IdentityRecord(
                        1L,
                        "admin@example.invalid",
                        "Admin",
                        "hash",
                        "ACTIVE",
                        false,
                        7L)));
        when(passwordCapability.verify("password", "hash")).thenReturn(true);
        when(identityAccountCapability.findActivePlatformAdmin(1L))
                .thenReturn(java.util.Optional.of(new PlatformAdminRecord(
                        2L, 1L, "PLATFORM_SUPER_ADMIN", true)));
        when(jwtIssuerCapability.issuePlatformMfaChallengeToken(any()))
                .thenReturn("mfa-challenge");
        when(jwtIssuerCapability.getIdentityTokenExpirationSeconds()).thenReturn(300L);

        LoginResult result = authFlow.loginPlatformAdmin(
                new LoginCommand("admin@example.invalid", "password", "127.0.0.1"));

        assertEquals(LoginStatus.MFA_REQUIRED, result.status());
        assertEquals("mfa-challenge", result.identityToken());
        verify(jwtIssuerCapability, never()).issuePlatformAdminToken(any());
    }

    @Test
    void wrongPlatformPasswordRecordsFailedLoginAttempt() {
        IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
        TenantAccessCapability tenantAccessCapability = mock(TenantAccessCapability.class);
        PasswordCapability passwordCapability = mock(PasswordCapability.class);
        JwtIssuerCapability jwtIssuerCapability = mock(JwtIssuerCapability.class);
        AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                identityAccountCapability,
                tenantAccessCapability,
                passwordCapability,
                jwtIssuerCapability,
                null);

        when(identityAccountCapability.findIdentityByEmail("admin@example.invalid"))
                .thenReturn(java.util.Optional.of(new IdentityRecord(
                        1L,
                        "admin@example.invalid",
                        "Admin",
                        "hash",
                        "ACTIVE",
                        false,
                        7L)));
        when(passwordCapability.verify("wrong", "hash")).thenReturn(false);

        AuthFlowException ex = assertThrows(AuthFlowException.class,
                () -> authFlow.loginPlatformAdmin(
                        new LoginCommand("admin@example.invalid", "wrong", "127.0.0.1")));

        assertEquals(AuthFlowException.CODE_INVALID_CREDENTIALS, ex.getErrorCode());
        verify(identityAccountCapability).recordFailedLogin(1L, 5, 15, "127.0.0.1");
        verify(jwtIssuerCapability, never()).issuePlatformMfaChallengeToken(any());
    }

    @Test
    void actorLoginWithoutMembershipReturnsRestrictedIdentityTokenForPreLinking() {
        IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
        TenantAccessCapability tenantAccessCapability = mock(TenantAccessCapability.class);
        PasswordCapability passwordCapability = mock(PasswordCapability.class);
        JwtIssuerCapability jwtIssuerCapability = mock(JwtIssuerCapability.class);
        AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                identityAccountCapability,
                tenantAccessCapability,
                passwordCapability,
                jwtIssuerCapability,
                null);

        when(identityAccountCapability.findIdentityByEmail("owner@example.invalid"))
                .thenReturn(java.util.Optional.of(new IdentityRecord(
                        1L,
                        "owner@example.invalid",
                        "Owner",
                        "hash",
                        "ACTIVE",
                        false,
                        7L)));
        when(passwordCapability.verify("password", "hash")).thenReturn(true);
        when(tenantAccessCapability.getActiveMemberships(1L)).thenReturn(java.util.List.of());
        when(jwtIssuerCapability.issueIdentityToken(any())).thenReturn("identity-token");

        LoginResult result = authFlow.loginActor(
                new LoginCommand("owner@example.invalid", "password", "127.0.0.1"));

        assertEquals(LoginStatus.SELECT_TENANT, result.status());
        assertEquals("identity-token", result.identityToken());
        assertEquals(java.util.List.of(), result.tenantOptions());
        ArgumentCaptor<JwtIssuerCapability.IdentityTokenRequest> request =
                ArgumentCaptor.forClass(JwtIssuerCapability.IdentityTokenRequest.class);
        verify(jwtIssuerCapability).issueIdentityToken(request.capture());
        assertEquals(7L, request.getValue().tokenVersion(), "the version of the identity the token is for");
        verify(jwtIssuerCapability, never()).issueActorAccessToken(any());
    }

    @Test
    void aLockedPlatformLoginIsRefusedBeforeThePasswordIsChecked() {
        IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
        TenantAccessCapability tenantAccessCapability = mock(TenantAccessCapability.class);
        PasswordCapability passwordCapability = mock(PasswordCapability.class);
        JwtIssuerCapability jwtIssuerCapability = mock(JwtIssuerCapability.class);
        AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                identityAccountCapability,
                tenantAccessCapability,
                passwordCapability,
                jwtIssuerCapability,
                null);

        when(identityAccountCapability.findIdentityByEmail("admin@example.invalid"))
                .thenReturn(java.util.Optional.of(new IdentityRecord(
                        1L,
                        "admin@example.invalid",
                        "Admin",
                        "hash",
                        "ACTIVE",
                        false,
                        7L)));
        when(identityAccountCapability.platformLoginLockedUntil(1L))
                .thenReturn(java.util.Optional.of(Instant.now().plusSeconds(600)));

        AuthFlowException ex = assertThrows(AuthFlowException.class,
                () -> authFlow.loginPlatformAdmin(
                        new LoginCommand("admin@example.invalid", "password", "127.0.0.1")));

        assertEquals(AuthFlowException.CODE_ACCOUNT_LOCKED, ex.getErrorCode());
        verify(passwordCapability, never()).verify(any(), any());
        verify(identityAccountCapability, never()).recordFailedLogin(any(), anyInt(), anyInt(), any());
    }

    /** Root BRX-RS-SECURITY-014: the lock of the platform login says nothing about the other logins. */
    @Test
    void theOtherLoginsNeitherAskForTheLockOfThePlatformLoginNorCountTheirFailuresThere() {
        IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
        TenantAccessCapability tenantAccessCapability = mock(TenantAccessCapability.class);
        PasswordCapability passwordCapability = mock(PasswordCapability.class);
        JwtIssuerCapability jwtIssuerCapability = mock(JwtIssuerCapability.class);
        AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                identityAccountCapability,
                tenantAccessCapability,
                passwordCapability,
                jwtIssuerCapability,
                null);

        when(identityAccountCapability.findIdentityByEmail("owner@example.invalid"))
                .thenReturn(java.util.Optional.of(new IdentityRecord(
                        1L,
                        "owner@example.invalid",
                        "Owner",
                        "hash",
                        "ACTIVE",
                        false,
                        7L)));
        when(passwordCapability.verify("password", "hash")).thenReturn(true);
        when(tenantAccessCapability.getActiveMemberships(1L)).thenReturn(java.util.List.of());
        when(jwtIssuerCapability.issueIdentityToken(any())).thenReturn("identity-token");

        AuthFlowException wrong = assertThrows(AuthFlowException.class,
                () -> authFlow.loginActor(new LoginCommand("owner@example.invalid", "wrong", "127.0.0.1")));
        LoginResult result = authFlow.loginActor(
                new LoginCommand("owner@example.invalid", "password", "127.0.0.1"));

        assertEquals(AuthFlowException.CODE_INVALID_CREDENTIALS, wrong.getErrorCode());
        assertEquals("identity-token", result.identityToken());
        verify(identityAccountCapability, never()).platformLoginLockedUntil(any());
        verify(identityAccountCapability, never()).recordFailedLogin(any(), anyInt(), anyInt(), any());
        verify(identityAccountCapability, never()).recordSuccessfulLogin(any(), any());
    }

        @Test
        void mfaVerifyDelegatesToRegisteredSupport() {
                IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
        TenantAccessCapability tenantAccessCapability = mock(TenantAccessCapability.class);
                PasswordCapability passwordCapability = mock(PasswordCapability.class);
                JwtIssuerCapability jwtIssuerCapability = mock(JwtIssuerCapability.class);
                MfaLoginSupport mfaLoginSupport = mock(MfaLoginSupport.class);
                AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                                identityAccountCapability,
                tenantAccessCapability,
                                passwordCapability,
                                jwtIssuerCapability,
                                null,
                                null,
                                () -> mfaLoginSupport);
                MfaVerifyCommand command = new MfaVerifyCommand("challenge", "123456");
                LoginResult expected = new LoginResult(
                                LoginStatus.COMPLETE,
                                "access",
                                "refresh",
                                3600L,
                                null,
                                null,
                                1L,
                                "Admin",
                                "admin@example.invalid",
                                "PLATFORM_SUPER_ADMIN",
                                java.util.List.of("PLATFORM_SUPER_ADMIN"),
                                java.util.List.of("platform:admin:list"),
                                false,
                                false);
                when(mfaLoginSupport.verify(command)).thenReturn(expected);

                assertEquals(expected, authFlow.mfaVerify(command));
        }

        @Test
        void mfaVerifyFailsClosedWhenSupportIsAbsent() {
                IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
        TenantAccessCapability tenantAccessCapability = mock(TenantAccessCapability.class);
                PasswordCapability passwordCapability = mock(PasswordCapability.class);
                JwtIssuerCapability jwtIssuerCapability = mock(JwtIssuerCapability.class);
                AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                                identityAccountCapability,
                tenantAccessCapability,
                                passwordCapability,
                                jwtIssuerCapability,
                                null);

                AuthFlowException ex = assertThrows(AuthFlowException.class,
                                () -> authFlow.mfaVerify(new MfaVerifyCommand("challenge", "123456")));

                assertEquals(AuthFlowException.CODE_CAPABILITY_UNAVAILABLE, ex.getErrorCode());
        }
}
