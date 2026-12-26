/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.NestedExceptionUtils;

import io.runtime.orchestrator.outbox.OutboxRelayAutoConfiguration;
import io.runtime.orchestrator.outbox.OutboxRelayPolicy;
import io.runtime.orchestrator.outbox.OutboxRelayProperties;

/**
 * Consumes every declared subscription from the broker the relay sends to (Kafka design §4.2, §11.1).
 * <p>The group starts with the host and waits on its own thread until the plugins have started and the
 * broker can be reached: no subscription takes an event before every required module started (root
 * BRX-RS-A-5). It then starts one consumption per subscription (root BRX-RS-MANIFEST-029), each of which prepares the
 * broker for itself, so that one the broker does not take holds back no other (Kafka design §14 K15). Stopping stops the
 * waiting, gives running handlers their cancellation signal, and lets each consumption finish the record in hand within
 * the relay's lease. With the in-process test double of automated tests (standard-link plan D250) the relay delivers
 * every event itself, so the group does nothing. A broker transport without an adapter that consumes from it stops the
 * host: its events would be sent and never received.</p>
 */
public final class EventSubscriptionGroup implements SmartLifecycle {

    /** How often the parked events of each subscription are counted again. */
    static final Duration PARKED_REFRESH = Duration.ofSeconds(15);
    /** How long to wait before the group does again what has failed. */
    static final Duration RETRY = Duration.ofSeconds(5);
    /** Parked events counted per subscription at most. */
    static final int PARKED_COUNT_LIMIT = 10_000;

    private static final Logger log = LoggerFactory.getLogger(EventSubscriptionGroup.class);

    private final OutboxRelayProperties properties;
    private final OutboxRelayPolicy policy;
    private final Supplier<EventDelivery> deliveries;
    private final Supplier<EventSubscriptionTransport> brokers;
    private final EventSubscriptionMetricsFactory metrics;
    /** By the name of the subscription, in the order they were started. */
    private final Map<String, EventSubscriptionTransport.Consumption> consumptions = new LinkedHashMap<>();
    private final Map<String, EventSubscriptionMetrics> subscriptionMetrics = new ConcurrentHashMap<>();
    private EventDelivery delivery;
    private EventSubscriptionTransport broker;
    private Thread supervisor;
    private volatile boolean stopping;
    private volatile boolean consuming;
    private volatile boolean running;
    /** Whether the broker holds what sending the events no subscription here takes needs. The supervisor's. */
    private boolean prepared;
    /** Why the group itself has not done all yet, or {@code null}. */
    private volatile Throwable failure;

    /**
     * Creates the group.
     *
     * @param properties relay settings: the transport, the polling delay and the lease
     * @param policy attempts, backoff and jitter of each subscription
     * @param deliveries supplies the delivery core; may supply {@code null}
     * @param brokers supplies the adapter that consumes from the broker; may supply {@code null}
     * @param metrics creates the metrics of each subscription
     */
    public EventSubscriptionGroup(
            OutboxRelayProperties properties,
            OutboxRelayPolicy policy,
            Supplier<EventDelivery> deliveries,
            Supplier<EventSubscriptionTransport> brokers,
            EventSubscriptionMetricsFactory metrics) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.deliveries = Objects.requireNonNull(deliveries, "deliveries must not be null");
        this.brokers = Objects.requireNonNull(brokers, "brokers must not be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics must not be null");
    }

    @Override
    public synchronized void start() {
        if (running || OutboxRelayAutoConfiguration.IN_PROCESS.equals(properties.getTransport())) {
            return;
        }
        broker = brokers.get();
        if (broker == null) {
            throw new IllegalStateException("brix.outbox.relay.transport=" + properties.getTransport()
                + " sends events to a broker, but no adapter consumes them from it");
        }
        Duration retention = broker.retention();
        if (!retention.isZero() && policy.maxWait().compareTo(retention) >= 0) {
            throw new IllegalStateException("brix.outbox.relay.max-wait (" + policy.maxWait() + ") must be shorter than the"
                + " broker's retention (" + retention + "): a record that waits longer is gone before it can be parked");
        }
        delivery = deliveries.get();
        if (delivery == null) {
            throw new IllegalStateException("Consuming events and commands needs the plugin runtime, owner persistence,"
                + " inboxes and the providers' command records");
        }
        stopping = false;
        prepared = false;
        failure = null;
        supervisor = new Thread(this::supervise, "brix-event-subscriptions");
        supervisor.start();
        running = true;
    }

    @Override
    public void stop() {
        Thread waiting;
        List<EventSubscriptionTransport.Consumption> started;
        synchronized (this) {
            if (!running) {
                return;
            }
            stopping = true;
            waiting = supervisor;
            started = List.copyOf(consumptions.values());
            consumptions.clear();
        }
        waiting.interrupt();
        try {
            waiting.join(properties.getLeaseDuration().toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        // Handlers still running see their cancellation signal before the consumptions wait for them. All of these have the
        // same time: one that waits for the broker keeps no other from hearing that it has to stop.
        delivery.stop();
        started.forEach(EventSubscriptionTransport.Consumption::beginStop);
        long until = System.nanoTime() + properties.getLeaseDuration().toNanos();
        started.forEach(consumption -> consumption.stop(Duration.ofNanos(Math.max(0, until - System.nanoTime()))));
        consuming = false;
        running = false;
        log.info("event=event.subscriptions_stopped subscriptions={}", started.size());
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * Whether every subscription is being consumed.
     *
     * @return readiness
     */
    public synchronized boolean isReady() {
        return consuming && consumptions.values().stream().allMatch(EventSubscriptionTransport.Consumption::running);
    }

    /**
     * What the host's health reports about the subscriptions (Kafka design §14 K10).
     *
     * @return the consumers' state
     */
    public synchronized SubscriptionsState state() {
        int running = (int) consumptions.values().stream().filter(EventSubscriptionTransport.Consumption::running).count();
        List<String> left = consumptions.entrySet().stream().filter(entry -> entry.getValue().away())
            .map(Map.Entry::getKey).toList();
        Duration longest = consumptions.values().stream()
            .map(EventSubscriptionTransport.Consumption::handlingFor)
            .max(Duration::compareTo)
            .orElse(Duration.ZERO);
        List<String> failures = new ArrayList<>();
        consumptions.forEach((name, consumption) -> {
            Throwable failed = consumption.failure();
            if (failed != null) {
                failures.add(name + ": " + reason(failed));
            }
        });
        Throwable failed = failure;
        if (failed != null) {
            failures.add(reason(failed));
        }
        return new SubscriptionsState(consuming, consumptions.size(), running, left, longest, failures);
    }

    /**
     * The consumers' state.
     *
     * @param consuming whether the group has started its consumers; it waits for the plugins and the broker first
     * @param consumers how many consumers it started
     * @param running how many of them are consuming
     * @param left the subscriptions this host has left to the others, since their handlers do not come back
     * @param longestHandling how long the longest-running record has been in its handler
     * @param failures what keeps a subscription from being consumed now, by its name, or the group from preparing the
     *     topics of the event types no subscription here takes; all of it is tried again
     */
    public record SubscriptionsState(boolean consuming, int consumers, int running, List<String> left,
            Duration longestHandling, List<String> failures) {
    }

    private void supervise() {
        try {
            while (true) {
                pause(goOn());
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    /** Does what is left to do and says how long to wait then. No failure ends the thread: no other would go on. */
    private Duration goOn() {
        try {
            if (!consuming) {
                if (!delivery.ready() || !broker.ready()) {
                    return properties.getPollDelay();
                }
                try {
                    consume(subscriptions());
                } finally {
                    // Also while one cannot be started: what the others park counts.
                    countParked();
                }
            } else {
                countParked();
            }
            if (!prepared) {
                if (!broker.ready()) {
                    // What has failed before has not been tried again.
                    return RETRY;
                }
                Set<String> eventTypes = new TreeSet<>(delivery.publishedEventTypes());
                delivery.subscriptions().forEach(declared -> eventTypes.remove(declared.subscription().eventType()));
                broker.prepare(eventTypes);
                prepared = true;
            }
            failure = null;
            return PARKED_REFRESH;
        } catch (RuntimeException | Error failed) {
            if (!stopping) {
                if (failure == null || NestedExceptionUtils.getMostSpecificCause(failure).getClass()
                        != NestedExceptionUtils.getMostSpecificCause(failed).getClass()) {
                    log.warn("event=event.subscriptions_incomplete consuming={}", consuming, failed);
                } else {
                    log.warn("event=event.subscriptions_incomplete consuming={} again={}", consuming, reason(failed));
                }
                failure = failed;
            }
            return RETRY;
        }
    }

    private List<ConsumedSubscription> subscriptions() {
        List<ConsumedSubscription> subscriptions = new ArrayList<>(delivery.subscriptions().stream()
            .map(declared -> new ConsumedSubscription(declared.pluginId(), declared.subscription().handlerId(),
                declared.subscription().eventType(), ConsumedSubscription.EVENT))
            .toList());
        // Kafka design §14 K22: each provided command is consumed like a subscription, from its command's topic.
        subscriptions.addAll(delivery.commandProvisions());
        return subscriptions;
    }

    /** Starts the subscriptions that are not consumed yet. One that cannot be started holds back no other. */
    private synchronized void consume(List<ConsumedSubscription> subscriptions) {
        if (stopping) {
            return;
        }
        List<String> names = subscriptions.stream().map(ConsumedSubscription::name).toList();
        Set<String> withoutPause = new TreeSet<>(properties.getSubscriptionsWithoutPause());
        Map<String, Throwable> unstarted = new LinkedHashMap<>();
        for (ConsumedSubscription subscription : subscriptions) {
            if (consumptions.containsKey(subscription.name())) {
                continue;
            }
            try {
                EventSubscriptionMetrics meters = metrics.forSubscription(subscription.name());
                subscriptionMetrics.put(subscription.name(), meters);
                SubscriptionDelivery deliveries = new SubscriptionDelivery(subscription, delivery, policy, meters);
                if (withoutPause.contains(subscription.name())) {
                    deliveries = deliveries.withoutPause();
                }
                consumptions.put(subscription.name(), broker.consume(subscription, deliveries));
            } catch (RuntimeException | Error failed) {
                unstarted.put(subscription.name(), failed);
            }
        }
        if (!unstarted.isEmpty()) {
            throw new IllegalStateException("These subscriptions could not be started: " + unstarted.keySet(),
                unstarted.values().iterator().next());
        }
        List<String> unknown = withoutPause.stream().filter(name -> !name.isBlank() && !names.contains(name)).toList();
        if (!unknown.isEmpty()) {
            // A plugin that was taken out must not keep the host from starting (root BRX-RS-RESILIENCE-004).
            log.warn("event=event.subscriptions_without_pause_unknown names={} reason=no subscription of this host is called "
                + "that; check brix.outbox.relay.subscriptions-without-pause", unknown);
        }
        consuming = true;
        log.info("event=event.subscriptions_started subscriptions={} without_pause={}", names,
            names.stream().filter(withoutPause::contains).toList());
    }

    /** What failed, and why in the end, such as a right the broker does not give. */
    private static String reason(Throwable failure) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(failure);
        return cause == failure ? failure.toString() : failure.getMessage() + ": " + cause;
    }

    private void countParked() {
        try {
            Map<String, List<ParkedEvent>> parked = broker.parked(PARKED_COUNT_LIMIT);
            subscriptionMetrics.forEach((name, meters) -> {
                List<ParkedEvent> events = parked.get(name);
                if (events != null) {
                    meters.recordParkedNow(events.size());
                }
            });
        } catch (RuntimeException failure) {
            log.debug("event=event.parked_count_failed", failure);
        }
    }

    private void pause(Duration duration) throws InterruptedException {
        if (stopping) {
            throw new InterruptedException("the subscription group is stopping");
        }
        Thread.sleep(duration.toMillis());
    }
}
