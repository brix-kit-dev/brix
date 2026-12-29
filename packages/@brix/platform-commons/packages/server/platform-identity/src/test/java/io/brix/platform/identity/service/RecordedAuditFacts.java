package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import io.brix.platform.audit.core.service.PlatformAuditService;
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.event.IdentityAuditFactRecordedEvent;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.event.IntegrationEvent;

/**
 * Stands in for the identity owner's outbox: keeps the events a test publishes, in order. A fact with an action that
 * the platform audit owner refuses fails the test: in a host it would never be recorded.
 */
final class RecordedAuditFacts implements EventBusCapability {

    private final List<IntegrationEvent> published = new ArrayList<>();
    private final IdentityAuditFacts publisher = new IdentityAuditFacts(this);
    /** Whether the outbox takes nothing. */
    boolean failing;
    /** The action whose fact the outbox does not take, if any. */
    String failingAction;

    /** The publisher to hand to the code under test. */
    IdentityAuditFacts publisher() {
        return publisher;
    }

    /** The published audit facts, in order. */
    List<IdentityAuditFact> facts() {
        return published.stream()
            .filter(IdentityAuditFactRecordedEvent.class::isInstance)
            .map(event -> ((IdentityAuditFactRecordedEvent) event).payload())
            .toList();
    }

    /** Every published event, in order. */
    List<IntegrationEvent> published() {
        return List.copyOf(published);
    }

    /** The published facts' actions, in order. */
    List<String> actions() {
        return facts().stream().map(IdentityAuditFact::action).toList();
    }

    @Override
    public void publishIntegration(IntegrationEvent event) {
        if (failing || event instanceof IdentityAuditFactRecordedEvent recorded
            && recorded.payload().action().equals(failingAction)) {
            throw new IllegalStateException("the outbox takes nothing");
        }
        if (event instanceof IdentityAuditFactRecordedEvent recorded) {
            assertTrue(PlatformAuditService.IDENTITY_FACTS.contains(recorded.payload().action()),
                "platform-audit takes no " + recorded.payload().action() + " from platform-identity");
        }
        published.add(event);
    }
}
