package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.bootstrap.SuperAdminBootstrapProperties;
import io.brix.platform.identity.core.IdGenerator;
import io.brix.platform.identity.entity.BootstrapState;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.entity.SetupToken;
import io.brix.platform.identity.internal.BootstrapStatusView;
import io.brix.platform.identity.internal.CreateFirstPlatformAdminCommand;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.NotificationCapability;

@ExtendWith(MockitoExtension.class)
class PlatformBootstrapAdministrationServiceTest {

    private static final String CODE = "9f86d081884c7d659a2feaa0c55ad015";

    @Mock
    private BootstrapStateRepository bootstrapStateRepository;

    @Mock
    private IdentityRepository identityRepository;

    @Mock
    private PlatformAdminRepository platformAdminRepository;

    @Mock
    private SetupTokenRepository setupTokenRepository;

    private final RecordedAuditFacts audit = new RecordedAuditFacts();

    private SuperAdminBootstrapProperties properties;

    @BeforeEach
    void setUp() {
        properties = new SuperAdminBootstrapProperties();
        properties.setEnabled(true);
        properties.setSetupCode(CODE);
    }

    @Test
    void statusCanOpenStageAWithoutWritingBootstrapState() {
        when(bootstrapStateRepository.findById(BootstrapState.SINGLETON_ID))
                .thenReturn(Optional.empty());
        when(platformAdminRepository.countCompletedFormalSuperAdmins()).thenReturn(0L);

        PlatformBootstrapAdministrationService service = service(Optional.empty());

        BootstrapStatusView status = service.status();

        assertEquals(true, status.open());
        verify(bootstrapStateRepository, never()).save(any(BootstrapState.class));
        verifyNoInteractions(identityRepository, setupTokenRepository);
        assertEquals(List.of(), audit.facts());
    }

    /** The code is good again after each start, whatever time the session before the start has left behind. */
    @Test
    void theStatusSaysHowLongThisHostTakesTheSetupCode() {
        BootstrapState before = openedWithTheSetupCode();
        before.setSetupCodeExpiresAt(OffsetDateTime.now().minusHours(1));
        when(bootstrapStateRepository.findById(BootstrapState.SINGLETON_ID)).thenReturn(Optional.of(before));
        when(platformAdminRepository.countCompletedFormalSuperAdmins()).thenReturn(0L);

        OffsetDateTime until = service(Optional.empty()).status().setupCodeExpiresAt();

        assertTrue(until.isAfter(OffsetDateTime.now().plusMinutes(14)), until.toString());
        assertTrue(until.isBefore(OffsetDateTime.now().plusMinutes(16)), until.toString());

        before.complete(7L);
        assertNull(service(Optional.empty()).status().setupCodeExpiresAt());
    }

    @Test
    void createFirstAdminFlushesIdentityAndAdminBeforeIssuingSetupToken() {
        BootstrapState state = openedWithTheSetupCode();
        state.activateSession("session-jti", OffsetDateTime.now().plusMinutes(5));

        NotificationCapability notification = mock(NotificationCapability.class);
        IdGenerator idGenerator = new IdGenerator() {
            private long next = 1000L;

            @Override
            public long nextId() {
                return next++;
            }

            @Override
            public long parseTimestamp(long id) {
                return id;
            }

            @Override
            public long parseWorkerId(long id) {
                return 0L;
            }
        };

        when(bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID))
                .thenReturn(Optional.of(state));
        when(platformAdminRepository.countCompletedFormalSuperAdmins()).thenReturn(0L);
        when(identityRepository.existsByEmail("owner@example.invalid")).thenReturn(false);
        when(identityRepository.save(any(Identity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(platformAdminRepository.save(any(PlatformAdmin.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(setupTokenRepository.save(any(SetupToken.class))).thenAnswer(invocation -> invocation.getArgument(0));

        PlatformBootstrapAdministrationService service = new PlatformBootstrapAdministrationService(
                properties,
                bootstrapStateRepository,
                identityRepository,
                platformAdminRepository,
                setupTokenRepository,
                links(notification),
                idGenerator,
                Optional.of(notification),
                audit.publisher());

        service.createFirstAdmin(new CreateFirstPlatformAdminCommand(
                "session-jti",
                "Owner",
                "owner@example.invalid",
                null));
        assertFalse(state.isBootstrapSessionUsable("session-jti", OffsetDateTime.now()),
                "the same transaction spends the session");

        InOrder order = inOrder(identityRepository, platformAdminRepository, setupTokenRepository);
        order.verify(identityRepository).save(any(Identity.class));
        order.verify(identityRepository).flush();
        order.verify(platformAdminRepository).save(any(PlatformAdmin.class));
        order.verify(platformAdminRepository).flush();
        order.verify(setupTokenRepository).save(any(SetupToken.class));
        verify(notification).send(any());
        assertEquals(List.of(PlatformAuditActions.BOOTSTRAP_ADMIN_CREATED, PlatformAuditActions.SETUP_TOKEN_ISSUED), audit.actions());
        List<String> targetTypes = audit.facts().stream().map(fact -> fact.targetType()).toList();
        assertEquals(List.of("IDENTITY", "IDENTITY"), targetTypes);
        assertEquals(true, audit.facts().stream()
                .allMatch(fact -> IdentityAuditFacts.REASON_BOOTSTRAP.equals(fact.reasonCode())));
    }

    @Test
    void createFirstAdminAcceptsOnlyTheUnusedUnexpiredSessionOpenedLast() {
        // Point 10b-7a (D96, D99): the runtime verified a token; the owner still decides whether its session is usable.
        PlatformBootstrapAdministrationService service = service(Optional.of(mock(NotificationCapability.class)));
        when(platformAdminRepository.countCompletedFormalSuperAdmins()).thenReturn(0L);

        BootstrapState replaced = openedWithTheSetupCode();
        replaced.activateSession("older-session", OffsetDateTime.now().plusMinutes(5));
        replaced.activateSession("newer-session", OffsetDateTime.now().plusMinutes(5));
        BootstrapState spent = openedWithTheSetupCode();
        spent.activateSession("spent-session", OffsetDateTime.now().plusMinutes(5));
        spent.consumeSession();
        BootstrapState expired = openedWithTheSetupCode();
        expired.activateSession("expired-session", OffsetDateTime.now().minusSeconds(1));
        when(bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID))
                .thenReturn(Optional.of(replaced), Optional.of(spent), Optional.of(expired));

        for (String session : List.of("older-session", "spent-session", "expired-session")) {
            // Contract 3.0.0 (standard-link queue item 39, 39g, D269): the contract's code, 400.
            PlatformBootstrapAdministrationException rejected = assertThrows(
                    PlatformBootstrapAdministrationException.class,
                    () -> service.createFirstAdmin(new CreateFirstPlatformAdminCommand(
                            session, "Owner", "owner@example.invalid", null)), session);
            assertEquals(PlatformBootstrapAdministrationException.Code.BOOTSTRAP_SESSION_INVALID, rejected.code(),
                    session);
        }
        verify(identityRepository, never()).save(any(Identity.class));
        verify(platformAdminRepository, never()).save(any(PlatformAdmin.class));
        verify(setupTokenRepository, never()).save(any(SetupToken.class));
        verify(bootstrapStateRepository, never()).save(any(BootstrapState.class));
        assertEquals(List.of(), audit.facts());
    }

    private static BootstrapState openedWithTheSetupCode() {
        BootstrapState state = new BootstrapState();
        state.openSetupCode(SecretHashing.sha256Base64Url(CODE), OffsetDateTime.now().plusMinutes(15));
        return state;
    }

    private PlatformSetupLinks links(NotificationCapability notification) {
        return new PlatformSetupLinks(setupTokenRepository, new FixedIdGenerator(), () -> notification,
                "https://id.example.invalid/auth/platform/setup", audit.publisher());
    }

    private PlatformBootstrapAdministrationService service(Optional<NotificationCapability> notificationCapability) {
        return new PlatformBootstrapAdministrationService(
                properties,
                bootstrapStateRepository,
                identityRepository,
                platformAdminRepository,
                setupTokenRepository,
                links(null),
                new FixedIdGenerator(),
                notificationCapability,
                audit.publisher());
    }

    private static final class FixedIdGenerator implements IdGenerator {

        private long next = 1000L;

        @Override
        public long nextId() {
            return next++;
        }

        @Override
        public long parseTimestamp(long id) {
            return id;
        }

        @Override
        public long parseWorkerId(long id) {
            return 0L;
        }
    }
}
