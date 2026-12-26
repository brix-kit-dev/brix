/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.apache.kafka.common.TopicPartition;

import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.ParkedEvent;

/**
 * What one subscription has parked, as far as this host has read the subscription's parking topic (waits and connections
 * design §3.2).
 *
 * <p>The topic is read from its beginning, and again from there whenever reading it was interrupted. This host knows what
 * is parked once the topic was read up to where it ended when that began. Until then operators are told that it does not
 * know (root BRX-RS-RESILIENCE-005; standard-link plan D89). The deliveries go on with the list from before, which holds
 * all that was parked of the partitions this host has had since; only a partition it gets meanwhile waits
 * ({@link #hasRead}).</p>
 */
final class ParkingTopic {

    private final ConsumedSubscription subscription;
    private final String name;
    /** The list in hand, or {@code null} while there is none. */
    private Listing list;
    /** The list that is being read from the beginning and takes its place, or {@code null} while the topic is followed. */
    private Listing next;
    private Map<TopicPartition, Long> ends;
    /** Since when the topic cannot be followed, as {@link System#nanoTime()} says, or {@code null} while it is. */
    private Long unreadSince = System.nanoTime();

    ParkingTopic(ConsumedSubscription subscription, String name) {
        this.subscription = Objects.requireNonNull(subscription, "subscription must not be null");
        this.name = Objects.requireNonNull(name, "name must not be null");
    }

    ConsumedSubscription subscription() {
        return subscription;
    }

    String name() {
        return name;
    }

    /**
     * Finds a parked event.
     *
     * @throws IllegalStateException while this host does not know what is parked
     */
    synchronized Optional<Parked> find(String eventId) {
        if (unreadSince != null) {
            throw new IllegalStateException("This host has not read " + name + " yet");
        }
        return Optional.ofNullable(list.events.get(eventId));
    }

    /** The parked events, or empty while this host does not know what is parked. */
    synchronized Optional<List<Parked>> all() {
        return unreadSince != null ? Optional.empty() : Optional.of(List.copyOf(list.events.values()));
    }

    /** Whether the list in hand holds an event. A delivery asks this once {@link #hasRead} has said that it may. */
    synchronized boolean isParked(String eventId) {
        return list != null && list.events.containsKey(eventId);
    }

    /** Whether the list in hand holds all that was in the topic before it ended there. */
    synchronized boolean hasRead(Map<TopicPartition, Long> ended) {
        return list != null && list.reaches(ended);
    }

    /** How long this host has not been able to follow the topic; zero while it is. */
    synchronized Duration unreadFor() {
        return unreadSince == null ? Duration.ZERO : Duration.ofNanos(System.nanoTime() - unreadSince);
    }

    /** An event was parked: this host wrote it, or has read it. */
    synchronized void add(Parked event) {
        if (list != null) {
            list.events.put(event.event().eventId(), event);
        }
        if (next != null) {
            next.events.put(event.event().eventId(), event);
        }
    }

    /** An event was released: this host wrote its tombstone. */
    synchronized void remove(String eventId) {
        if (list != null) {
            list.events.remove(eventId);
        }
        if (next != null) {
            next.events.remove(eventId);
        }
    }

    /**
     * The topic is read from its beginning now.
     *
     * @param ended where it ended when that was asked: read up to there, the new list takes the place of the one in hand
     */
    synchronized void begin(Map<TopicPartition, Long> ended) {
        next = new Listing();
        ends = ended;
    }

    /** The reader has read an event, or its tombstone when {@code event} is {@code null}. */
    synchronized void read(String eventId, Parked event) {
        Listing read = next == null ? list : next;
        if (event == null) {
            read.events.remove(eventId);
        } else {
            read.events.put(eventId, event);
        }
    }

    /** The reader has got this far. */
    synchronized void reached(Map<TopicPartition, Long> positions) {
        (next == null ? list : next).positions.putAll(positions);
        if (next != null && next.reaches(ends)) {
            list = next;
            next = null;
            unreadSince = null;
        }
    }

    /** The topic cannot be read any more; it is read again from its beginning later. */
    synchronized void lost() {
        next = null;
        if (unreadSince == null) {
            unreadSince = System.nanoTime();
        }
    }

    /** What a host keeps of a parked record: what it lists and where the record is, never its value. */
    record Parked(ParkedEvent event, int partition, long offset) {
    }

    /** The events of a topic up to these positions. */
    private static final class Listing {

        private final Map<String, Parked> events = new HashMap<>();
        private final Map<TopicPartition, Long> positions = new HashMap<>();

        boolean reaches(Map<TopicPartition, Long> ended) {
            return ended.entrySet().stream().allMatch(end -> positions.getOrDefault(end.getKey(), -1L) >= end.getValue());
        }
    }
}
