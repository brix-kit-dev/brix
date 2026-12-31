package io.brix.platform.identity.event;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.brix.platform.identity.PlatformIdentityPlugin;
import io.runtime.orchestrator.event.conformance.EventSchemaContract;
import io.runtime.sdk.event.identity.FirstOwnerInviteeSetupCompletedEvent;

/**
 * Each event the identity owner publishes has its schema file, and the schema matches the payload the owner
 * writes (Kafka design D24).
 */
class IdentityEventSchemasTest {

    @Test
    void everyPublishedEventMatchesItsSchema() {
        EventSchemaContract.verify(PlatformIdentityPlugin.class, Map.of(
            IdentityAuditFactRecordedEvent.EVENT_TYPE, new IdentityAuditFact("SUPER_ADMIN_LOGIN_SUCCESS", 7L,
                "platform-identity", "PASSKEY", "7", "办公室的安全密钥", List.of(910001L), true, "login", null,
                "4bf92f3577b34da6a3ce929d0e0e4736", "10.0.0.x", null, null),
            InviteeSetupCompletedEvent.EVENT_TYPE, new FirstOwnerInviteeSetupCompletedEvent(7L)));
    }

    @Test
    void aFactWithoutActorOrTenantsStillMatches() {
        // A failed login names no actor and reaches no tenant.
        EventSchemaContract.verify(PlatformIdentityPlugin.class, Map.of(
            IdentityAuditFactRecordedEvent.EVENT_TYPE, new IdentityAuditFact("SUPER_ADMIN_LOGIN_FAILED", null,
                "platform-identity", "IDENTITY", null, null, null, false, "login-failures-exceeded", "AUTH_FAILED",
                null, null, null, null),
            InviteeSetupCompletedEvent.EVENT_TYPE, new FirstOwnerInviteeSetupCompletedEvent(7L)));
    }

    @Test
    void whatAnOperatorAskedForMatchesToo() {
        EventSchemaContract.verify(PlatformIdentityPlugin.class, Map.of(
            IdentityAuditFactRecordedEvent.EVENT_TYPE, new IdentityAuditFact("SETUP_TOKEN_ISSUED", null,
                "platform-identity", "IDENTITY", "7", null, null, true, "operator-reset", null, null, null,
                new IdentityAuditFact.OperatorRequest("alice", "lost the phone", "met in person"), null),
            InviteeSetupCompletedEvent.EVENT_TYPE, new FirstOwnerInviteeSetupCompletedEvent(7L)));
    }

    /** A reset has how they made sure of the person, a revocation only why. */
    @Test
    void whatOneAdministratorDidToAnotherMatchesToo() {
        String targetType = "PLATFORM_ADMIN";
        for (String confirmation : new String[] {"met in person", null}) {
            EventSchemaContract.verify(PlatformIdentityPlugin.class, Map.of(
                IdentityAuditFactRecordedEvent.EVENT_TYPE, new IdentityAuditFact("SUPER_ADMIN_REVOKED", 7L,
                    "platform-identity", targetType, "21", null, null, true, "platform-operation", null, null, null,
                    null, new IdentityAuditFact.AdministratorRequest("lost the phone", confirmation)),
                InviteeSetupCompletedEvent.EVENT_TYPE, new FirstOwnerInviteeSetupCompletedEvent(7L)));
        }
    }
}
