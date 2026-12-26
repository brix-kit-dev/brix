/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Low-cardinality metrics of one subscription a broker consumes for (Kafka design §4.5).
 */
public interface EventSubscriptionMetrics {

    /** Records nothing, for tests and minimal hosts. */
    EventSubscriptionMetrics NOOP = new EventSubscriptionMetrics() {
    };

    default void recordDelivered(String eventType) {
    }

    default void recordRetry(String eventType, String errorCode) {
    }

    default void recordParked(String eventType, String errorCode) {
    }

    /** How many events the subscription holds parked now. */
    default void recordParkedNow(int count) {
    }

    /** How many records this host has still to do: those it has not read, and those it has read and not finished. */
    default void recordLag(long records) {
    }

    /**
     * What this host is at: how many records are in handlers now, and how many it has read and not finished, those in
     * handlers included.
     */
    default void recordWindow(int handling, int unfinished) {
    }

    /** How long this host has not been able to tell which records are parked; zero when it can. */
    default void recordParkingUnread(Duration age) {
    }

    /** How long the record has been failing that began to first; zero when none is. */
    default void recordStalled(Duration age) {
    }

    /**
     * How often threads of the subscription's handler were given up on this host and count against it, those that were at
     * work together counted once: at {@value SubscriptionWindow#GIVES_UP} the host leaves the subscription to the others.
     */
    default void recordTimesStuck(int times) {
    }

    /**
     * Whether the subscription pauses on this host, since one message after another was not done, or has paused for as long
     * as it may and none was done since.
     */
    default void recordPaused(boolean paused) {
    }

    /**
     * Watches the consumer from outside its thread (Kafka design §14 K10): the gauges are read when they are
     * scraped, so a consumer that stopped, or a handler that hangs, still shows.
     *
     * @param handlingFor how long the record has been in its handler that has been there longest, zero when none is
     * @param running whether this host consumes the subscription now
     */
    default void watch(Supplier<Duration> handlingFor, BooleanSupplier running) {
    }
}
