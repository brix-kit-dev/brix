package io.brix.platform.identity.service;

import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.brix.platform.audit.core.repository.PlatformAuditLogRepository;
import io.brix.platform.audit.core.service.PlatformAuditService;
import io.brix.platform.audit.internal.PlatformAuditRejectedException;
import io.brix.platform.audit.internal.RecordPlatformAuditCommand;
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.event.IdentityAuditFactRecordedEvent;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.IdGeneratorCapability;
import io.runtime.sdk.event.IntegrationEvent;

/**
 * Stands in for the identity owner's outbox: keeps the events a test publishes, in order. A fact that the platform
 * audit owner refuses, for its action or the form of a field, fails the test: in a host it would never be recorded.
 */
final class RecordedAuditFacts implements EventBusCapability {

    /** The audit owner's own checks. What passes them is not kept here. */
    private final PlatformAuditService audit = new PlatformAuditService(
        mock(PlatformAuditLogRepository.class,
            call -> "save".equals(call.getMethod().getName()) ? call.getArgument(0) : null),
        mock(IdGeneratorCapability.class, call -> "1"));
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
            takenByTheAudit(recorded);
        }
        published.add(event);
    }

    /** As platform-audit's handler hands a fact on. */
    private void takenByTheAudit(IdentityAuditFactRecordedEvent recorded) {
        IdentityAuditFact fact = recorded.payload();
        String trace = Objects.requireNonNullElse(fact.traceId(), "trace-of-the-delivery");
        try {
            audit.recordIdentityFact(new RecordPlatformAuditCommand(fact.action(), fact.actorIdentityId(),
                fact.executionIdentity(), fact.targetType(), fact.targetId(), fact.affectedTenants(), fact.success(),
                fact.reasonCode(), fact.errorCode(), trace, fact.sourceIp(), null), null, recorded.getTimestamp());
        } catch (PlatformAuditRejectedException refused) {
            throw new AssertionError("platform-audit does not take " + fact, refused);
        }
    }
}
