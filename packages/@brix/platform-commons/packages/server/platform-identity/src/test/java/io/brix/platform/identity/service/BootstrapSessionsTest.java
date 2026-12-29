package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.bootstrap.SuperAdminBootstrapProperties;
import io.brix.platform.identity.entity.BootstrapState;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException.Code;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.BootstrapSessionCapability.BootstrapSession;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.JwtIssuerCapability.BootstrapSetupTokenRequest;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * The session of the bootstrap: one is open at a time, it is written down by its token's name, and whatever refuses it
 * writes and records nothing (super-admin {@code BRX-SA-BOOT-004}).
 */
@ExtendWith(MockitoExtension.class)
class BootstrapSessionsTest {

    @Mock
    private BootstrapStateRepository bootstrap;

    @Mock
    private PlatformAdminRepository administrators;

    @Mock
    private JwtIssuerCapability issuer;

    private final RecordedAuditFacts audit = new RecordedAuditFacts();
    private final SuperAdminBootstrapProperties properties = new SuperAdminBootstrapProperties();
    private boolean inOneUnitOfWork;

    @BeforeEach
    void anInstallationThatWaitsForItsFirstAdministrator() {
        properties.setEnabled(true);
        properties.setSetupCode("setup-code");
        lenient().when(bootstrap.findByIdForUpdate(BootstrapState.SINGLETON_ID)).thenAnswer(call -> {
            assertTrue(inOneUnitOfWork);
            return Optional.empty();
        });
    }

    @Test
    void theSetupCodeOpensASessionThatIsWrittenDownByItsTokensName() {
        when(issuer.issueBootstrapSetupToken(any())).thenReturn("bootstrap-jwt");

        BootstrapSession session = sessions(Optional.of(issuer)).open("setup-code", "203.0.113.7");

        assertEquals("bootstrap-jwt", session.accessToken());
        assertEquals(300, session.expiresInSeconds());
        assertFalse(session.toString().contains("bootstrap-jwt"));
        ArgumentCaptor<BootstrapSetupTokenRequest> signed = ArgumentCaptor.forClass(BootstrapSetupTokenRequest.class);
        verify(issuer).issueBootstrapSetupToken(signed.capture());
        assertEquals(List.of("bootstrap:status", "bootstrap:create-first-admin"), signed.getValue().permissions());
        assertEquals(300, signed.getValue().expiresInSeconds(), "the token ends with its session");
        ArgumentCaptor<BootstrapState> written = ArgumentCaptor.forClass(BootstrapState.class);
        verify(bootstrap).save(written.capture());
        BootstrapState state = written.getValue();
        assertEquals(BootstrapState.SINGLETON_ID, state.getId());
        assertEquals(SecretHashing.sha256Base64Url("setup-code"), state.getSetupCodeHash());
        // Point 10b-7a (D99): the runtime names the session by its jti after it has verified the token.
        assertEquals(signed.getValue().jti(), state.getBootstrapSessionJti());
        assertTrue(state.isBootstrapSessionUsable(signed.getValue().jti(), OffsetDateTime.now().plusSeconds(290)));
        assertFalse(state.isBootstrapSessionUsable(signed.getValue().jti(), OffsetDateTime.now().plusSeconds(301)));
        assertFalse(state.isCompleted());
        verify(administrators).countCompletedFormalSuperAdmins();
        verifyNoMoreInteractions(administrators);
        assertEquals(List.of(PlatformAuditActions.BOOTSTRAP_SESSION_OPENED), audit.actions());
        assertEquals(null, audit.facts().get(0).actorIdentityId(), "nobody has signed in");
        assertEquals(IdentityAuditFacts.REASON_BOOTSTRAP, audit.facts().get(0).reasonCode());
        assertEquals("203.0.113.0/24", audit.facts().get(0).sourceIp());
    }

    @Test
    void aCompletedBootstrapOpensNone() {
        BootstrapState completed = new BootstrapState();
        completed.complete(42L);
        doReturn(Optional.of(completed)).when(bootstrap).findByIdForUpdate(BootstrapState.SINGLETON_ID);

        assertRefused(Code.BOOTSTRAP_CLOSED, "setup-code");
    }

    @Test
    void aSuperAdministratorWhoHasSetUpClosesTheBootstrap() {
        when(administrators.countCompletedFormalSuperAdmins()).thenReturn(1L);

        assertRefused(Code.BOOTSTRAP_CLOSED, "setup-code");
    }

    @Test
    void aDisabledBootstrapOpensNone() {
        properties.setEnabled(false);

        assertRefused(Code.BOOTSTRAP_DISABLED, "setup-code");
        assertFalse(inOneUnitOfWork);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "wrong-code"})
    void aMissingSetupCodeIsRefusedAsAWrongOne(String presented) {
        assertRefused(Code.BOOTSTRAP_SETUP_CODE_INVALID, presented);
        // The setups of the administrators wait for the row of the bootstrap: nobody holds it without the code.
        assertFalse(inOneUnitOfWork);
        verifyNoInteractions(bootstrap, administrators);
    }

    @Test
    void anInstallationThatConfiguredNoSetupCodeRefusesEveryCode() {
        properties.setSetupCode("  ");

        assertRefused(Code.BOOTSTRAP_SETUP_CODE_INVALID, "setup-code");
    }

    @Test
    void withoutAJwtIssuerNoneIsOpened() {
        assertSame(Code.JWT_ISSUER_MISSING, assertThrows(PlatformBootstrapAdministrationException.class,
            () -> sessions(Optional.empty()).open("setup-code", null)).code());
        verify(bootstrap, never()).save(any(BootstrapState.class));
    }

    private void assertRefused(Code code, String presented) {
        assertSame(code, assertThrows(PlatformBootstrapAdministrationException.class,
            () -> sessions(Optional.of(issuer)).open(presented, null)).code());
        verify(bootstrap, never()).save(any(BootstrapState.class));
        verifyNoInteractions(issuer);
        assertEquals(List.of(), audit.facts());
    }

    private BootstrapSessions sessions(Optional<JwtIssuerCapability> jwtIssuer) {
        return new BootstrapSessions(properties, bootstrap, administrators, jwtIssuer, audit.publisher(),
            new UnitOfWork() {
                @Override
                public <T> T required(Supplier<T> work) {
                    inOneUnitOfWork = true;
                    return work.get();
                }

                @Override
                public <T> T readOnly(Supplier<T> work) {
                    throw new AssertionError("opening a session writes it down");
                }
            });
    }
}
