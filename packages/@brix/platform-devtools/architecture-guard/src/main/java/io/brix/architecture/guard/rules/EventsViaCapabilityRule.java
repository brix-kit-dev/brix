/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.architecture.guard.rules;

import com.tngtech.archunit.lang.ArchRule;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import io.brix.architecture.guard.ArchitectureLayers;

/**
 * Events Must Be Published Via EventBusCapability Rule.
 *
 * <p>Direct use of Spring ApplicationEventPublisher is forbidden.
 * A plugin publishes with EventBusCapability and declares its subscriptions in its manifest,
 * so that events reach other processes (via Kafka) and the runtime delivers them.</p>
 *
 * <h2>Checks</h2>
 * <ul>
 *   <li>No dependency on ApplicationEventPublisher (publishing)</li>
 *   <li>No @EventListener annotation (subscribing)</li>
 *   <li>No extending ApplicationEvent (custom events)</li>
 * </ul>
 *
 * @since 3.1.0
 */
public final class EventsViaCapabilityRule {

    private EventsViaCapabilityRule() {}

    /** Forbid direct use of Spring ApplicationEventPublisher. */
    public static ArchRule rule() {
        return noClasses()
                .should().dependOnClassesThat()
                .haveFullyQualifiedName(ArchitectureLayers.APPLICATION_EVENT_PUBLISHER)
                .because("Direct Spring ApplicationEventPublisher usage is forbidden. " +
                        "Publish with EventBusCapability.publishIntegration()");
    }

    /**
     * Forbid @EventListener annotation in business modules.
     *
     * <p>A plugin declares a subscription under {@code events.subscribes} of its manifest and binds an
     * {@code EventHandler} factory to it; the runtime delivers the events.</p>
     *
     * <p>A module without methods, such as an api artifact of constants, has nothing to check: the rule passes it.
     * The rules about classes still fail a module without classes.</p>
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noEventListenerAnnotation() {
        return noMethods()
                .should().beAnnotatedWith(ArchitectureLayers.EVENT_LISTENER)
                .because("@EventListener annotation is forbidden in business modules. " +
                        "Declare the subscription under events.subscribes in the manifest and bind an EventHandler")
                .allowEmptyShould(true);
    }

    /**
     * Forbid extending Spring ApplicationEvent.
     *
     * <p>Custom events should use runtime-sdk-api event types,
     * not Spring's ApplicationEvent hierarchy.</p>
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noApplicationEventSubclass() {
        return noClasses()
                .should().beAssignableTo(ArchitectureLayers.APPLICATION_EVENT)
                .because("Extending ApplicationEvent is forbidden. " +
                        "Use IntegrationEvent from runtime-sdk-api");
    }
}
