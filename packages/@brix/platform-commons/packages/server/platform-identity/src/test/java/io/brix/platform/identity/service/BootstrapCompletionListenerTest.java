package io.brix.platform.identity.service;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

import io.brix.platform.identity.entity.BootstrapState;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.enums.PlatformAdminRole;
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;

class BootstrapCompletionListenerTest {

    private final BootstrapStateRepository states = mock(BootstrapStateRepository.class);
    private final IdentityRepository identities = mock(IdentityRepository.class);
    private final PlatformAdminRepository administrators = mock(PlatformAdminRepository.class);
    private final SetupTokenRepository links = mock(SetupTokenRepository.class);
    private final RecordedAuditFacts audit = new RecordedAuditFacts();
    private final BootstrapCompletionListener listener =
        new BootstrapCompletionListener(states, identities, administrators, links, audit.publisher());

    @Test
    void anAdministratorWhoHasAPasskeyClosesTheBootstrap() {
        BootstrapState state = openBootstrap();
        administrator(IdentityStatus.ACTIVE).setMfaEnabled(true);

        assertTrue(listener.completeIfEligible(2L, "203.0.113.9"));

        assertNotNull(state.getCompletedAt());
        assertEquals(2L, state.getCompletedByIdentityId());
        verify(states).save(state);
        verify(links).useUpOfOthers(eq(2L), eq(SetupTokenPurposes.INITIAL_SETUP), any());
        assertEquals(List.of("BOOTSTRAP_CLOSED"), audit.actions());
        IdentityAuditFact closed = audit.facts().get(0);
        assertEquals("2 BOOTSTRAP null bootstrap 203.0.113.0/24", closed.actorIdentityId() + " " + closed.targetType()
            + " " + closed.targetId() + " " + closed.reasonCode() + " " + closed.sourceIp());

        // Another administrator later, who sets up with a link of their own.
        assertFalse(listener.completeIfEligible(2L, "203.0.113.9"));
        assertEquals(1, audit.facts().size());
    }

    @Test
    void anAdministratorWithoutAPasskeyDoesNotCloseItEarly() {
        BootstrapState state = openBootstrap();
        PlatformAdmin grant = administrator(IdentityStatus.PENDING_SETUP);

        assertFalse(listener.completeIfEligible(2L, null));

        // The staff's second factor is none of the platform's (super-admin §15.3).
        Identity identity = identities.findById(2L).orElseThrow();
        identity.setStatus(IdentityStatus.ACTIVE);
        identity.setMfaEnabled(true);
        assertFalse(listener.completeIfEligible(2L, null));

        assertNull(state.getCompletedAt());
        verify(states, never()).save(state);
        verify(identities, never()).save(identity);
        verify(administrators, never()).save(grant);
        verifyNoInteractions(links);
        assertEquals(List.of(), audit.facts());
    }

    private BootstrapState openBootstrap() {
        BootstrapState state = new BootstrapState();
        state.setId(BootstrapState.SINGLETON_ID);
        when(states.findByIdForUpdate(BootstrapState.SINGLETON_ID)).thenReturn(Optional.of(state));
        return state;
    }

    private PlatformAdmin administrator(IdentityStatus status) {
        Identity identity = new Identity("admin@example.invalid", "Admin");
        identity.setId(2L);
        identity.setStatus(status);
        PlatformAdmin grant = new PlatformAdmin(2L, PlatformAdminRole.PLATFORM_SUPER_ADMIN);
        grant.setId(20L);
        when(identities.findById(2L)).thenReturn(Optional.of(identity));
        when(administrators.findByIdentityId(2L)).thenReturn(Optional.of(grant));
        return grant;
    }
}
