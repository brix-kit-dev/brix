/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import java.time.Clock;
import java.time.Duration;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.web.annotation.WebEndpoint;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Configuration;

import io.runtime.orchestrator.event.EventDelivery;
import io.runtime.orchestrator.event.EventDeliveryProvider;
import io.runtime.orchestrator.event.EventDeliveryScopes;
import io.runtime.orchestrator.event.EventInboxStore;
import io.runtime.orchestrator.event.EventSubscriptionGroup;
import io.runtime.orchestrator.event.EventSubscriptionMetricsFactory;
import io.runtime.orchestrator.event.EventSubscriptionTransport;
import io.runtime.orchestrator.event.EventsEndpoint;
import io.runtime.orchestrator.command.CommandDelivery;
import io.runtime.orchestrator.command.CommandMetrics;
import io.runtime.orchestrator.command.CommandProviders;
import io.runtime.orchestrator.command.MicrometerCommandMetrics;
import io.runtime.orchestrator.command.OwnerCommandIdempotency;
import io.runtime.orchestrator.endpoint.OwnerEndpointIdempotency;
import io.runtime.orchestrator.event.BestEffortEventMetrics;
import io.runtime.orchestrator.event.BestEffortEventSender;
import io.runtime.orchestrator.event.MicrometerBestEffortEventMetrics;
import io.runtime.orchestrator.event.MicrometerEventSubscriptionMetrics;
import io.runtime.orchestrator.event.PluginEventSubscribers;
import io.runtime.orchestrator.event.QueuedBestEffortSender;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.tracing.MessageTracing;


import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configuration for the L2B outbox relay managed resource.
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "brix.outbox.relay", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(OutboxRelayProperties.class)
public class OutboxRelayAutoConfiguration {

    /** The transport of every host: the relay publishes to Kafka and the subscriptions consume from it. */
    public static final String KAFKA = "kafka";

    /**
     * The name of the in-process transport, a test double for automated tests (standard-link plan D250, D253). It
     * ships in runtime-orchestrator's {@code tests} jar, never in a host: a host set to it has no transport and
     * does not start. A test that registers the double as the {@link OutboxTransport} bean selects it by this
     * name, and then the relay delivers every event itself and no subscription is consumed.
     */
    public static final String IN_PROCESS = "in-process";

    @Bean
    @ConditionalOnMissingBean
    public OutboxRelayPolicy outboxRelayPolicy(OutboxRelayProperties properties) {
        return new OutboxRelayPolicy(
            properties.getBatchSize(),
            properties.getMaxAttempts(),
            properties.getLeaseDuration(),
            properties.getRetryBackoffBase(),
            properties.getRetryJitterMax(),
            properties.getRetryBackoffMax(),
            properties.getMaxWait());
    }

    /**
     * The delivery core the subscription group and the events endpoint share (Kafka design §4.1), and the
     * in-process test double with them. It is built when one of them first needs it, after every bean exists.
     */
    @Bean
    @ConditionalOnMissingBean
    public EventDeliveryProvider eventDeliveryProvider(
            OutboxRelayProperties properties,
            ObjectProvider<PluginRuntimeManager> plugins,
            ObjectProvider<OwnerPersistenceProvider> owners,
            ObjectProvider<EventInboxStore> inbox,
            ObjectProvider<EventDeliveryScopes> scopes,
            ObjectProvider<MessageTracing> tracing,
            ObjectProvider<OwnerCommandIdempotency> commandIdempotency,
            ObjectProvider<CommandMetrics> commandMetrics) {
        return new EventDeliveryProvider(() -> {
            PluginRuntimeManager runtime = plugins.getIfAvailable();
            OwnerPersistenceProvider persistence = owners.getIfAvailable();
            EventInboxStore inboxes = inbox.getIfAvailable();
            OwnerCommandIdempotency idempotency = commandIdempotency.getIfAvailable();
            if (runtime == null || persistence == null || inboxes == null || idempotency == null) {
                return null;
            }
            Clock clock = Clock.systemUTC();
            Duration deadline = properties.getLeaseDuration().dividedBy(2);
            MessageTracing spans = tracing.getIfAvailable(() -> MessageTracing.NOOP);
            // Kafka design §14 K22: the same core delivers commands to their providers.
            CommandDelivery commands = new CommandDelivery(CommandProviders.of(runtime), persistence, inboxes,
                idempotency, clock, deadline, spans, commandMetrics.getIfAvailable(() -> CommandMetrics.NOOP));
            return new EventDelivery(new PluginEventSubscribers(runtime), persistence, inboxes, clock, deadline,
                scopes.getIfAvailable(() -> EventDeliveryScopes.ENVELOPE), spans, commands);
        });
    }

    /**
     * One relay per owner outbox, sending through the transport bean the host provides: Kafka's, from the Kafka
     * adapter. A host without one does not start (standard-link plan D250).
     */
    @Bean
    @ConditionalOnMissingBean
    public OutboxRelayGroup outboxRelayGroup(
            OutboxRelayProperties properties,
            OutboxRelayPolicy policy,
            ObjectProvider<OutboxStoreRegistry> stores,
            ObjectProvider<OutboxTransport> transport,
            ObjectProvider<OutboxRelayMetricsFactory> metrics,
            ObjectProvider<MessageTracing> tracing) {
        return new OutboxRelayGroup(properties, policy, stores::getIfAvailable, transport::getIfAvailable,
            outbox -> metrics.getIfAvailable(() -> OutboxRelayMetricsFactory.NOOP).forOutbox(outbox),
            tracing.getIfAvailable(() -> MessageTracing.NOOP));
    }

    /**
     * BEST_EFFORT events skip the outbox but go out through the relay's transport, so the same subscriptions
     * receive them (Kafka design §14 K21). They leave from a queue, so the call that published one does not wait for
     * the broker (waits and connections design §3.3, D388).
     */
    @Bean
    @ConditionalOnMissingBean(BestEffortEventSender.class)
    public QueuedBestEffortSender bestEffortEventSender(ObjectProvider<OutboxTransport> transport,
            ObjectProvider<BestEffortEventMetrics> metrics) {
        return new QueuedBestEffortSender(transport::getObject,
            metrics.getIfAvailable(() -> BestEffortEventMetrics.NOOP));
    }

    /**
     * Consumes every declared subscription from the broker the relay sends to (Kafka design §4.2); with the
     * in-process test double the relay delivers and the group does nothing.
     */
    @Bean
    @ConditionalOnMissingBean
    public EventSubscriptionGroup eventSubscriptionGroup(
            OutboxRelayProperties properties,
            OutboxRelayPolicy policy,
            EventDeliveryProvider deliveries,
            ObjectProvider<EventSubscriptionTransport> broker,
            ObjectProvider<EventSubscriptionMetricsFactory> metrics) {
        return new EventSubscriptionGroup(properties, policy, deliveries, broker::getIfAvailable,
            subscription -> metrics.getIfAvailable(() -> EventSubscriptionMetricsFactory.NOOP).forSubscription(subscription));
    }

    /** The subscriptions' consumers in the host's health, when the host has the health API (Kafka design §14 K10). */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    static class EventSubscriptionsHealth {

        @Bean
        @ConditionalOnMissingBean(name = "eventSubscriptionsHealthIndicator")
        io.runtime.orchestrator.event.EventSubscriptionsHealthIndicator eventSubscriptionsHealthIndicator(
                EventSubscriptionGroup group) {
            return new io.runtime.orchestrator.event.EventSubscriptionsHealthIndicator(group);
        }
    }

    /** Relay meters per owner outbox, when the host has Micrometer. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class OutboxRelayMeters {

        @Bean
        @ConditionalOnMissingBean
        OutboxRelayMetricsFactory outboxRelayMetricsFactory(ObjectProvider<MeterRegistry> registry) {
            return MicrometerOutboxRelayMetrics.factory(registry::getIfAvailable);
        }

        @Bean
        @ConditionalOnMissingBean
        EventSubscriptionMetricsFactory eventSubscriptionMetricsFactory(ObjectProvider<MeterRegistry> registry) {
            return MicrometerEventSubscriptionMetrics.factory(registry::getIfAvailable);
        }

        @Bean
        @ConditionalOnMissingBean
        BestEffortEventMetrics bestEffortEventMetrics(ObjectProvider<MeterRegistry> registry) {
            return new MicrometerBestEffortEventMetrics(registry::getIfAvailable);
        }

        @Bean
        @ConditionalOnMissingBean
        MessageRetentionMetrics messageRetentionMetrics(ObjectProvider<MeterRegistry> registry) {
            return new MicrometerMessageRetentionMetrics(registry::getIfAvailable);
        }

        @Bean
        @ConditionalOnMissingBean
        CommandMetrics commandMetrics(ObjectProvider<MeterRegistry> registry) {
            return new MicrometerCommandMetrics(registry::getIfAvailable);
        }
    }

    /**
     * Deletes expired messaging records (Kafka design D34, §14 K16); the Host refuses to start when the inbox
     * retention is shorter than the outbox's plus the broker's.
     *
     * @param properties relay properties, with the retentions
     * @param outboxes the owner outboxes
     * @param inboxes the owner inboxes
     * @param idempotency the providers' idempotency records
     * @param broker the adapter that consumes from the broker, which knows the broker's retention
     * @param metrics where passes are reported
     * @return the cleaning
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "brix.outbox.relay.retention", name = "enabled", havingValue = "true",
        matchIfMissing = true)
    public MessageRetention messageRetention(
            OutboxRelayProperties properties,
            ObjectProvider<OutboxStoreRegistry> outboxes,
            ObjectProvider<EventInboxStore> inboxes,
            ObjectProvider<OwnerCommandIdempotency> idempotency,
            ObjectProvider<OwnerEndpointIdempotency> answers,
            ObjectProvider<EventSubscriptionTransport> broker,
            ObjectProvider<MessageRetentionMetrics> metrics) {
        EventSubscriptionTransport transport = broker.getIfAvailable();
        return new MessageRetention(outboxes::getIfAvailable, inboxes::getIfAvailable, idempotency::getIfAvailable,
            answers::getIfAvailable, properties.getRetention(), transport == null ? Duration.ZERO : transport.retention(),
            metrics.getIfAvailable(() -> MessageRetentionMetrics.NOOP), Clock.systemUTC());
    }

    /** The management endpoints for parked messages and parked events, when the host has actuator. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(WebEndpoint.class)
    static class OutboxManagement {

        @Bean
        @ConditionalOnMissingBean
        OutboxEndpoint outboxEndpoint(
                OutboxRelayProperties properties,
                ObjectProvider<OutboxStoreRegistry> stores,
                ObjectProvider<MessageOperationAudit> audit) {
            return new OutboxEndpoint(stores::getIfAvailable, audit::getIfAvailable,
                properties.getRetention().getOutbox(), Clock.systemUTC());
        }

        @Bean
        @ConditionalOnMissingBean
        EventsEndpoint eventsEndpoint(
                ObjectProvider<EventSubscriptionTransport> broker,
                EventDeliveryProvider deliveries,
                ObjectProvider<MessageOperationAudit> audit) {
            return new EventsEndpoint(broker::getIfAvailable, deliveries, audit::getIfAvailable);
        }
    }
}
