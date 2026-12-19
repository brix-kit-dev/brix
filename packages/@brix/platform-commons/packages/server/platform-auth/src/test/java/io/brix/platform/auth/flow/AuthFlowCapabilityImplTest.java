package io.brix.platform.auth.flow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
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
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginDecision;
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
            verify(identityAccountCapability, never()).completePlatformLogin(any(), any(), anyInt(), anyInt(), any());
            verify(identityAccountCapability, never())
                    .decidePlatformLogin(any(), anyBoolean(), anyInt(), anyInt(), any());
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
        when(identityAccountCapability.decidePlatformLogin(1L, true, 5, 15, "127.0.0.1"))
                .thenReturn(PlatformLoginDecision.PASSED);
        when(jwtIssuerCapability.issuePlatformMfaChallengeToken(any()))
                .thenReturn("mfa-challenge");
        when(jwtIssuerCapability.getIdentityTokenExpirationSeconds()).thenReturn(300L);

        LoginResult result = authFlow.loginPlatformAdmin(
                new LoginCommand("admin@example.invalid", "password", "127.0.0.1"));

        assertEquals(LoginStatus.MFA_REQUIRED, result.status());
        assertEquals("mfa-challenge", result.identityToken());
        ArgumentCaptor<JwtIssuerCapability.PlatformMfaChallengeTokenRequest> request =
                ArgumentCaptor.forClass(JwtIssuerCapability.PlatformMfaChallengeTokenRequest.class);
        verify(jwtIssuerCapability).issuePlatformMfaChallengeToken(request.capture());
        assertEquals(7L, request.getValue().tokenVersion(), "the version that went with the password");
        verify(jwtIssuerCapability, never()).issuePlatformAdminToken(any());
        // Root BRX-RS-SECURITY-014: whoever knows the password could else try codes without an end.
        verify(identityAccountCapability, never()).completePlatformLogin(any(), any(), anyInt(), anyInt(), any());
    }

    /** Attempts sent together may have locked the login after this one asked; its answer must not tell of the password. */
    @Test
    void aPasswordCheckedWhileOthersLockedThePlatformLoginIsRefusedTheSameWhetherItIsRight() {
        for (boolean right : java.util.List.of(true, false)) {
            IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
            PasswordCapability passwordCapability = mock(PasswordCapability.class);
            JwtIssuerCapability jwtIssuerCapability = mock(JwtIssuerCapability.class);
            AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                    identityAccountCapability,
                    mock(TenantAccessCapability.class),
                    passwordCapability,
                    jwtIssuerCapability,
                    null);
            when(identityAccountCapability.findIdentityByEmail("admin@example.invalid"))
                    .thenReturn(java.util.Optional.of(new IdentityRecord(
                            1L, "admin@example.invalid", "Admin", "hash", "ACTIVE", false, 7L)));
            when(passwordCapability.verify("password", "hash")).thenReturn(right);
            when(identityAccountCapability.findActivePlatformAdmin(1L))
                    .thenReturn(java.util.Optional.of(new PlatformAdminRecord(2L, 1L, "PLATFORM_SUPER_ADMIN", true)));
            when(identityAccountCapability.decidePlatformLogin(1L, right, 5, 15, "127.0.0.1"))
                    .thenReturn(PlatformLoginDecision.LOCKED);

            AuthFlowException ex = assertThrows(AuthFlowException.class,
                    () -> authFlow.loginPlatformAdmin(
                            new LoginCommand("admin@example.invalid", "password", "127.0.0.1")));

            assertEquals(AuthFlowException.CODE_ACCOUNT_LOCKED, ex.getErrorCode());
            assertEquals("Too many failed logins. Please try again later.", ex.getMessage());
            verify(jwtIssuerCapability, never()).issuePlatformMfaChallengeToken(any());
        }
    }

    /** Otherwise the count would tell whether the password of somebody who may not enter here is right. */
    @Test
    void theRightPasswordOfSomebodyWhoIsNoPlatformAdministratorIsAFailedLogin() {
        IdentityAccountCapability identityAccountCapability = mock(IdentityAccountCapability.class);
        PasswordCapability passwordCapability = mock(PasswordCapability.class);
        AuthFlowCapabilityImpl authFlow = new AuthFlowCapabilityImpl(
                identityAccountCapability,
                mock(TenantAccessCapability.class),
                passwordCapability,
                mock(JwtIssuerCapability.class),
                null);
        when(identityAccountCapability.findIdentityByEmail("staff@example.invalid"))
                .thenReturn(java.util.Optional.of(new IdentityRecord(
                        1L, "staff@example.invalid", "Staff", "hash", "ACTIVE", false, 7L)));
        when(passwordCapability.verify("password", "hash")).thenReturn(true);
        when(identityAccountCapability.findActivePlatformAdmin(1L)).thenReturn(java.util.Optional.empty());
        when(identityAccountCapability.decidePlatformLogin(1L, false, 5, 15, "127.0.0.1"))
                .thenReturn(PlatformLoginDecision.FAILED);

        AuthFlowException ex = assertThrows(AuthFlowException.class,
                () -> authFlow.loginPlatformAdmin(
                        new LoginCommand("staff@example.invalid", "password", "127.0.0.1")));

        assertEquals(AuthFlowException.CODE_INVALID_CREDENTIALS, ex.getErrorCode());
        verify(identityAccountCapability).decidePlatformLogin(1L, false, 5, 15, "127.0.0.1");
    }

    @Test
    void wrongPlatformPasswordIsAFailedLogin() {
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
        when(identityAccountCapability.findActivePlatformAdmin(1L))
                .thenReturn(java.util.Optional.of(new PlatformAdminRecord(2L, 1L, "PLATFORM_SUPER_ADMIN", true)));
        when(identityAccountCapability.decidePlatformLogin(1L, false, 5, 15, "127.0.0.1"))
                .thenReturn(PlatformLoginDecision.FAILED);

        AuthFlowException ex = assertThrows(AuthFlowException.class,
                () -> authFlow.loginPlatformAdmin(
                        new LoginCommand("admin@example.invalid", "wrong", "127.0.0.1")));

        assertEquals(AuthFlowException.CODE_INVALID_CREDENTIALS, ex.getErrorCode());
        verify(identityAccountCapability).decidePlatformLogin(1L, false, 5, 15, "127.0.0.1");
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
        verify(identityAccountCapability, never())
                .decidePlatformLogin(any(), anyBoolean(), anyInt(), anyInt(), any());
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
        verify(identityAccountCapability, never())
                .decidePlatformLogin(any(), anyBoolean(), anyInt(), anyInt(), any());
        verify(identityAccountCapability, never()).completePlatformLogin(any(), any(), anyInt(), anyInt(), any());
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
                MfaVerifyCommand command = new MfaVerifyCommand("challenge", "123456", "127.0.0.1");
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
                                () -> authFlow.mfaVerify(new MfaVerifyCommand("challenge", "123456", "127.0.0.1")));

                assertEquals(AuthFlowException.CODE_CAPABILITY_UNAVAILABLE, ex.getErrorCode());
        }
}
