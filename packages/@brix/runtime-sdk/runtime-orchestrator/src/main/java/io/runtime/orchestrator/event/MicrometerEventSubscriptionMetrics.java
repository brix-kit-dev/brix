/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Micrometer meters of one subscription a broker consumes for, tagged with the subscription's name
 * (Kafka design §4.5). Tags stay bounded: subscription, event type and error code, never an event id
 * or a tenant (root BRX-RS-OTEL-006).
 *
 * <p>{@value #PARKED_NOW} counts the events the subscription holds parked; one stays counted until
 * someone replays it, so an alert on it does not clear by itself.</p>
 */
public final class MicrometerEventSubscriptionMetrics implements EventSubscriptionMetrics {

    /** Events delivered and committed by the subscriber. */
    public static final String DELIVERED = "brix.event.delivered";
    /** Deliveries that failed and wait for a retry. */
    public static final String RETRIES = "brix.event.retries";
    /** Events parked after a permanent failure or their last attempt. */
    public static final String PARKED = "brix.event.parked";
    /** Events the subscription holds parked now. */
    public static final String PARKED_NOW = "brix.event.subscription.parked";
    /** Records this host has still to do: not read yet, or read and not finished. */
    public static final String LAG = "brix.event.subscription.lag";
    /** Records in the subscription's handler on this host now. */
    public static final String HANDLING = "brix.event.subscription.handling";
    /** Records this host has read and not finished: waiting for their turn, in the handler, or failing. */
    public static final String WINDOW = "brix.event.subscription.window";
    /**
     * How long this host has not been able to read which records are parked, in seconds. Partitions it gets meanwhile wait.
     */
    public static final String PARKING_UNREAD_AGE = "brix.event.subscription.parking.unread.age";
    /** How long the record has been failing that began to first, in seconds. */
    public static final String STALLED_AGE = "brix.event.subscription.stalled.age";
    /**
     * How often threads of the subscription's handler were given up on this host, those that were at work together counted
     * once; at four the host leaves the subscription's group.
     */
    public static final String TIMES_STUCK = "brix.event.subscription.times.stuck";
    /**
     * 1 while the subscription pauses on this host, since one record after another was not done, and after the longest
     * pause until one is done; 0 otherwise.
     */
    public static final String PAUSED = "brix.event.subscription.paused";
    /** How long the record has been in its handler that has been there longest (Kafka design §14 K10). */
    public static final String HANDLING_AGE = "brix.event.subscription.handling.age";
    /** 1 while the subscription's consumer is consuming, 0 when it has stopped. */
    public static final String RUNNING = "brix.event.subscription.consumer.running";

    private final MeterRegistry registry;
    private final String subscription;
    private final AtomicLong parkedNow = new AtomicLong();
    private final AtomicLong lag = new AtomicLong();
    private final AtomicLong handling = new AtomicLong();
    private final AtomicLong window = new AtomicLong();
    private final AtomicLong parkingUnreadSeconds = new AtomicLong();
    private final AtomicLong stalledSeconds = new AtomicLong();
    private final AtomicLong timesStuck = new AtomicLong();
    private final AtomicLong paused = new AtomicLong();
    private final AtomicReference<Supplier<Duration>> handlingFor = new AtomicReference<>();
    private final AtomicReference<BooleanSupplier> running = new AtomicReference<>();

    /**
     * Creates one set of meters per subscription and keeps it, so a consumer that restarts reports through
     * the gauges it registered first.
     *
     * @param registry supplies the meter registry; records nothing while it supplies {@code null}
     * @return the factory
     */
    public static EventSubscriptionMetricsFactory factory(Supplier<MeterRegistry> registry) {
        Objects.requireNonNull(registry, "registry must not be null");
        Map<String, EventSubscriptionMetrics> subscriptions = new ConcurrentHashMap<>();
        return subscription -> {
            MeterRegistry meters = registry.get();
            return meters == null
                ? NOOP
                : subscriptions.computeIfAbsent(subscription, name -> new MicrometerEventSubscriptionMetrics(meters, name));
        };
    }

    /**
     * Registers the subscription's gauges.
     *
     * @param registry meter registry
     * @param subscription the subscription's name
     */
    public MicrometerEventSubscriptionMetrics(MeterRegistry registry, String subscription) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
        this.subscription = Objects.requireNonNull(subscription, "subscription must not be null");
        Gauge.builder(PARKED_NOW, parkedNow, AtomicLong::get)
            .description("Events the subscription holds parked")
            .tag("subscription", subscription)
            .register(registry);
        Gauge.builder(LAG, lag, AtomicLong::get)
            .description("Records the subscription has not read, or read and not finished")
            .tag("subscription", subscription)
            .register(registry);
        Gauge.builder(HANDLING, handling, AtomicLong::get)
            .description("Records in the subscription's handler on this host")
            .tag("subscription", subscription)
            .register(registry);
        Gauge.builder(WINDOW, window, AtomicLong::get)
            .description("Records the subscription has read on this host and not finished")
            .tag("subscription", subscription)
            .register(registry);
        Gauge.builder(PARKING_UNREAD_AGE, parkingUnreadSeconds, AtomicLong::get)
            .description("How long this host has not been able to read which records are parked")
            .baseUnit("seconds")
            .tag("subscription", subscription)
            .register(registry);
        Gauge.builder(STALLED_AGE, stalledSeconds, AtomicLong::get)
            .description("How long the record has been failing that began to first")
            .baseUnit("seconds")
            .tag("subscription", subscription)
            .register(registry);
        Gauge.builder(TIMES_STUCK, timesStuck, AtomicLong::get)
            .description("How often threads of the subscription's handler were given up on this host")
            .tag("subscription", subscription)
            .register(registry);
        Gauge.builder(PAUSED, paused, AtomicLong::get)
            .description("Whether the subscription pauses on this host, or did so for as long as it may in vain")
            .tag("subscription", subscription)
            .register(registry);
    }

    @Override
    public void recordDelivered(String eventType) {
        counter(DELIVERED, "Events delivered and committed by the subscriber", eventType, null).increment();
    }

    @Override
    public void recordRetry(String eventType, String errorCode) {
        counter(RETRIES, "Event deliveries that failed and wait for a retry", eventType, errorCode).increment();
    }

    @Override
    public void recordParked(String eventType, String errorCode) {
        counter(PARKED, "Events parked after a permanent failure or their last attempt", eventType, errorCode)
            .increment();
    }

    @Override
    public void recordParkedNow(int count) {
        parkedNow.set(count);
    }

    @Override
    public void recordLag(long records) {
        lag.set(records);
    }

    @Override
    public void recordWindow(int inHandlers, int unfinished) {
        handling.set(inHandlers);
        window.set(unfinished);
    }

    @Override
    public void recordParkingUnread(Duration age) {
        parkingUnreadSeconds.set(age.toSeconds());
    }

    @Override
    public void recordStalled(Duration age) {
        stalledSeconds.set(age.toSeconds());
    }

    @Override
    public void recordTimesStuck(int times) {
        timesStuck.set(times);
    }

    @Override
    public void recordPaused(boolean pauses) {
        paused.set(pauses ? 1 : 0);
    }

    /**
     * {@inheritDoc}
     *
     * <p>The gauges read the consumer that watched last, so a consumer started again for the subscription
     * reports through the gauges registered first. They read it through this object's fields: Micrometer keeps a
     * gauge's state only weakly, and nothing else keeps the method references a consumer passes, so gauges
     * registered on those would read NaN after the next collection.</p>
     */
    @Override
    public void watch(Supplier<Duration> handlingFor, BooleanSupplier running) {
        this.handlingFor.set(Objects.requireNonNull(handlingFor, "handlingFor must not be null"));
        if (this.running.getAndSet(Objects.requireNonNull(running, "running must not be null")) != null) {
            return;
        }
        Gauge.builder(HANDLING_AGE, this.handlingFor, watched -> watched.get().get().toMillis() / 1000.0)
            .description("How long the record has been in the subscription's handler that has been there longest")
            .baseUnit("seconds")
            .tag("subscription", subscription)
            .register(registry);
        Gauge.builder(RUNNING, this.running, watched -> watched.get().getAsBoolean() ? 1 : 0)
            .description("Whether the subscription's consumer is consuming")
            .tag("subscription", subscription)
            .register(registry);
    }

    private Counter counter(String name, String description, String eventType, String errorCode) {
        Counter.Builder counter = Counter.builder(name)
            .description(description)
            .tag("subscription", subscription)
            .tag("type", eventType == null ? "unknown" : eventType);
        if (errorCode != null) {
            counter.tag("code", errorCode);
        }
        return counter.register(registry);
    }
}
