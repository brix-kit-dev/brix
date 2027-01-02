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

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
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

    private static final String CODE = "9f86d081884c7d659a2feaa0c55ad015";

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
        properties.setSetupCode(CODE);
        lenient().when(bootstrap.findByIdForUpdate(BootstrapState.SINGLETON_ID)).thenAnswer(call -> {
            assertTrue(inOneUnitOfWork);
            return Optional.empty();
        });
    }

    @Test
    void theSetupCodeOpensASessionThatIsWrittenDownByItsTokensName() {
        when(issuer.issueBootstrapSetupToken(any())).thenReturn("bootstrap-jwt");

        BootstrapSession session = sessions(Optional.of(issuer)).open(CODE, "203.0.113.7");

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
        assertEquals(SecretHashing.sha256Base64Url(CODE), state.getSetupCodeHash());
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

        assertRefused(Code.BOOTSTRAP_CLOSED, CODE);
    }

    @Test
    void aSuperAdministratorWhoHasSetUpClosesTheBootstrap() {
        when(administrators.countCompletedFormalSuperAdmins()).thenReturn(1L);

        assertRefused(Code.BOOTSTRAP_CLOSED, CODE);
    }

    @Test
    void aDisabledBootstrapOpensNone() {
        properties.setEnabled(false);

        assertRefused(Code.BOOTSTRAP_DISABLED, CODE);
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

        assertRefused(Code.BOOTSTRAP_SETUP_CODE_INVALID, CODE);
    }

    /** As `openssl rand` and the installation scripts make them. */
    @ParameterizedTest
    @ValueSource(strings = {CODE, "3q2+7wABAgMEBQYHCAkKCwwNDg8QERIT",
        "Zm9vYmFyLWJhei1xdXgtMDEyMzQ1Njc4"})
    void aHostWithARandomSetupCodeStarts(String random) {
        properties.setSetupCode(random);
        when(issuer.issueBootstrapSetupToken(any())).thenReturn("bootstrap-jwt");

        assertEquals("bootstrap-jwt", sessions(Optional.of(issuer)).open(random, null).accessToken());
    }

    /** 15 minutes after the start not even the right code opens a session, and the answer does not tell it apart. */
    @Test
    void theSetupCodeIsGoodForAShortTimeAfterTheStart() {
        Instant start = Instant.parse("2027-01-02T10:00:00Z");
        MutableClock clock = new MutableClock(start);
        when(issuer.issueBootstrapSetupToken(any())).thenReturn("bootstrap-jwt");
        BootstrapSessions started = sessions(Optional.of(issuer), clock);

        clock.now = start.plusSeconds(899);
        started.open(CODE, null);

        ArgumentCaptor<BootstrapState> written = ArgumentCaptor.forClass(BootstrapState.class);
        verify(bootstrap).save(written.capture());
        assertEquals(start.plusSeconds(900), written.getValue().getSetupCodeExpiresAt().toInstant());
        inOneUnitOfWork = false;
        clock.now = start.plusSeconds(900);
        for (String presented : new String[] {CODE, "wrong-code", null}) {
            assertSame(Code.BOOTSTRAP_SETUP_CODE_EXPIRED, assertThrows(
                PlatformBootstrapAdministrationException.class, () -> started.open(presented, null)).code());
        }
        assertFalse(inOneUnitOfWork);
    }

    /** Whoever guesses it is the administrator of the installation. */
    @ParameterizedTest
    @ValueSource(strings = {"open-sesame", "0123456789abcdef0123456789abcde", "replace_with_strong_one_time_setup_code",
        "00000000000000000000000000000000", "1111111111111111aaaaaaaaaaaaaaaa", "  9f86d081884c7d659a2feaa0c55ad01  ",
        "0123456789abcdef0123456789abcdef", "Password1Password1Password1Password1",
        "ReplaceWithStrongOneTimeSetupCode", "change-me-to-a-random-value-of-32-chars",
        "Your-Setup-Code-At-Least-32-Characters"})
    void aHostWithASetupCodeThatIsEasyToGuessDoesNotStart(String easy) {
        properties.setSetupCode(easy);

        String said = assertThrows(IllegalStateException.class, () -> sessions(Optional.of(issuer))).getMessage();

        assertTrue(said.contains("brix.platform.bootstrap.super-admin.setup-code"), said);
        assertFalse(said.contains(easy.trim()), "the log keeps what it says");
    }

    @Test
    void anInstallationThatHasItsAdministratorMayKeepAnyValue() {
        properties.setSetupCode("unused");
        properties.setEnabled(false);

        assertRefused(Code.BOOTSTRAP_DISABLED, "unused");
    }

    @Test
    void withoutAJwtIssuerNoneIsOpened() {
        assertSame(Code.JWT_ISSUER_MISSING, assertThrows(PlatformBootstrapAdministrationException.class,
            () -> sessions(Optional.empty()).open(CODE, null)).code());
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
        return sessions(jwtIssuer, Clock.systemDefaultZone());
    }

    private BootstrapSessions sessions(Optional<JwtIssuerCapability> jwtIssuer, Clock clock) {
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
            }, clock);
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
