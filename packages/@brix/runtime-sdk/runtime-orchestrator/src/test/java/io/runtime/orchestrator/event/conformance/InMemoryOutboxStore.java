/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event.conformance;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import io.runtime.orchestrator.command.SentCommand;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxBacklogSnapshot;
import io.runtime.orchestrator.outbox.OutboxMessageState;
import io.runtime.orchestrator.outbox.OutboxMessageStore;
import io.runtime.orchestrator.outbox.OutboxSearch;
import io.runtime.orchestrator.outbox.ParkedOutboxMessage;
import io.runtime.orchestrator.outbox.StoredOutboxMessage;
import io.runtime.sdk.event.EventReliability;

/**
 * An owner outbox in memory, with the claim, lease, retry and park rules of the JDBC store: what has been due longest
 * is claimed first, a row waits behind an earlier row of its type and partition key that waits for its retry, is in flight
 * or came due later, a claim counts an attempt, an expired lease makes the row claimable again, and only the claimant may
 * finish it.
 */
public final class InMemoryOutboxStore implements OutboxMessageStore {

    private enum Status { PENDING, IN_FLIGHT, PUBLISHED, PARKED, DISCARDED }

    private final String ownerId;
    private final List<Row> rows = new ArrayList<>();
    private long numbered;

    /** Creates the outbox of an owner whose name does not matter. */
    public InMemoryOutboxStore() {
        this("in-memory");
    }

    /**
     * Creates an owner's outbox.
     *
     * @param ownerId the owner
     */
    public InMemoryOutboxStore(String ownerId) {
        this.ownerId = ownerId;
    }

    /**
     * Holds a message, as the owner's bus writes it in the owner's unit of work. A BEST_EFFORT event has no row: the
     * owner's bus hands it to its sender (root BRX-RS-MESSAGE-033, item 1), and PostgreSQL refuses one.
     *
     * @param message the message
     */
    public synchronized void append(CanonicalOutboxMessage message) {
        if (EventReliability.BEST_EFFORT.name().equals(message.reliability())) {
            throw new IllegalArgumentException("a BEST_EFFORT event goes to its sender without an outbox");
        }
        rows.add(new Row(message, ++numbered));
    }

    /** Whether no message was ever written here. */
    public synchronized boolean isEmpty() {
        return rows.isEmpty();
    }

    @Override
    public synchronized List<CanonicalOutboxMessage> claimDue(
            String relayOwner, OffsetDateTime now, Duration leaseDuration, int batchSize, Set<String> leftOutTypes) {
        return claim(relayOwner, now, leaseDuration, batchSize, type -> !leftOutTypes.contains(type));
    }

    @Override
    public synchronized List<CanonicalOutboxMessage> claimDueOf(
            String relayOwner, OffsetDateTime now, Duration leaseDuration, int batchSize, String messageType) {
        return claim(relayOwner, now, leaseDuration, batchSize, messageType::equals);
    }

    private List<CanonicalOutboxMessage> claim(
            String relayOwner, OffsetDateTime now, Duration leaseDuration, int batchSize, Predicate<String> types) {
        // As the JDBC store: the candidates come from the rows as they are before this claim.
        List<Row> candidates = new ArrayList<>();
        for (Row row : rows.stream().sorted(Comparator.comparing((Row row) -> row.availableAt)).toList()) {
            if (candidates.size() == batchSize) {
                break;
            }
            boolean due = row.status == Status.PENDING && !row.availableAt.isAfter(now);
            boolean expired = row.status == Status.IN_FLIGHT && row.claimUntil.isBefore(now);
            if ((due || expired) && types.test(row.message.messageType()) && !waitsBehind(row, now)) {
                candidates.add(row);
            }
        }
        List<CanonicalOutboxMessage> claimed = new ArrayList<>();
        for (Row row : candidates) {
            row.status = Status.IN_FLIGHT;
            row.claimedBy = relayOwner;
            row.claimUntil = now.plus(leaseDuration);
            row.attempts++;
            claimed.add(row.claimed());
        }
        return claimed;
    }

    @Override
    public synchronized void markPublished(String relayOwner, String messageId, OffsetDateTime publishedAt) {
        Row row = claimedBy(relayOwner, messageId);
        row.status = Status.PUBLISHED;
        row.publishedAt = publishedAt;
    }

    @Override
    public synchronized void releaseForRetry(String relayOwner, String messageId, OffsetDateTime availableAt, String errorCode) {
        Row row = claimedBy(relayOwner, messageId);
        row.status = Status.PENDING;
        row.availableAt = availableAt;
        row.errorCode = errorCode;
    }

    @Override
    public synchronized void releaseUntried(String relayOwner, String messageId) {
        Row row = claimedBy(relayOwner, messageId);
        row.status = Status.PENDING;
        row.claimedBy = null;
        row.attempts = Math.max(0, row.attempts - 1);
    }

    @Override
    public synchronized void releaseWaiting(String relayOwner, String messageId, OffsetDateTime availableAt,
            String errorCode) {
        Row row = claimedBy(relayOwner, messageId);
        row.status = Status.PENDING;
        row.claimedBy = null;
        row.availableAt = availableAt;
        row.errorCode = errorCode;
        row.attempts = Math.max(0, row.attempts - 1);
    }

    @Override
    public synchronized void park(String relayOwner, String messageId, String errorCode, OffsetDateTime parkedAt) {
        Row row = claimedBy(relayOwner, messageId);
        row.status = Status.PARKED;
        row.errorCode = errorCode;
        row.availableAt = parkedAt;
    }

    @Override
    public synchronized OutboxBacklogSnapshot readBacklog(OffsetDateTime now) {
        long pending = rows.stream().filter(row -> row.status == Status.PENDING).count();
        long inFlight = rows.stream().filter(row -> row.status == Status.IN_FLIGHT).count();
        long parked = rows.stream().filter(row -> row.status == Status.PARKED).count();
        return new OutboxBacklogSnapshot(pending, inFlight, parked, oldest(Set.of(Status.PENDING), now),
            oldest(Set.of(Status.PENDING, Status.IN_FLIGHT), now));
    }

    private Duration oldest(Set<Status> statuses, OffsetDateTime now) {
        return rows.stream()
            .filter(row -> statuses.contains(row.status))
            .map(row -> Duration.between(row.message.occurredAt(), now))
            .max(Duration::compareTo)
            .orElse(Duration.ZERO);
    }

    @Override
    public synchronized List<ParkedOutboxMessage> listParked(int limit) {
        return rows.stream()
            .filter(row -> row.status == Status.PARKED)
            .limit(limit)
            .map(row -> new ParkedOutboxMessage(row.message.eventId(), row.message.messageId(), row.message.messageType(),
                row.message.schemaVersion(), row.message.producerPluginId(), row.message.tenantId(), row.attempts,
                row.errorCode, row.message.occurredAt(), row.availableAt))
            .toList();
    }

    @Override
    public synchronized boolean replayParked(String eventId, OffsetDateTime now) {
        for (Row row : rows) {
            if (row.status == Status.PARKED && row.message.eventId().equals(eventId)) {
                row.status = Status.PENDING;
                row.availableAt = now;
                row.attempts = 0;
                return true;
            }
        }
        return false;
    }

    @Override
    public synchronized Optional<OutboxMessageState> find(String eventId) {
        return rows.stream()
            .filter(row -> row.message.eventId().equals(eventId))
            .reduce((first, last) -> last)
            .map(row -> new OutboxMessageState(row.status.name(), row.publishedAt));
    }

    @Override
    public String ownerId() {
        return ownerId;
    }

    @Override
    public synchronized List<StoredOutboxMessage> latest(OutboxSearch search, int limit) {
        return rows.stream()
            .sorted(Comparator.comparingLong((Row row) -> row.seq).reversed())
            .filter(row -> search.messageType() == null || search.messageType().equals(row.message.messageType()))
            .filter(row -> search.statuses().isEmpty() || search.statuses().contains(row.status.name()))
            .filter(row -> search.eventId() == null || search.eventId().equals(row.message.eventId()))
            .filter(row -> search.createdBefore() == null || row.message.occurredAt().isBefore(search.createdBefore()))
            .filter(row -> search.seqBelow() == null || row.seq < search.seqBelow())
            .limit(limit)
            .map(row -> new StoredOutboxMessage(row.seq, row.message.eventId(), row.message.messageKind(),
                row.message.messageType(), row.message.schemaVersion(), row.message.producerPluginId(),
                row.message.tenantId(), row.status.name(), row.message.occurredAt(), row.publishedAt, row.availableAt,
                row.attempts, row.errorCode, row.message.traceparent()))
            .toList();
    }

    @Override
    public synchronized Optional<String> payload(String eventId) {
        return rows.stream()
            .filter(row -> row.message.eventId().equals(eventId))
            .reduce((first, last) -> last)
            .map(row -> row.message.payload());
    }

    @Override
    public synchronized boolean discardParked(String eventId, OffsetDateTime now) {
        for (Row row : rows) {
            if (row.status == Status.PARKED && row.message.eventId().equals(eventId)) {
                row.status = Status.DISCARDED;
                row.availableAt = now;
                return true;
            }
        }
        return false;
    }

    @Override
    public synchronized boolean republish(String eventId, OffsetDateTime now, OffsetDateTime publishedSince) {
        for (Row row : rows) {
            if (row.status == Status.PUBLISHED && row.message.eventId().equals(eventId)
                    && !row.publishedAt.isBefore(publishedSince)) {
                row.status = Status.PENDING;
                row.availableAt = now;
                row.attempts = 0;
                row.publishedAt = null;
                return true;
            }
        }
        return false;
    }

    @Override
    public synchronized int purge(OffsetDateTime before, int limit) {
        int purged = 0;
        for (java.util.Iterator<Row> rows = this.rows.iterator(); rows.hasNext() && purged < limit;) {
            Row row = rows.next();
            boolean published = row.status == Status.PUBLISHED && row.publishedAt.isBefore(before);
            boolean discarded = row.status == Status.DISCARDED && row.availableAt.isBefore(before);
            if (published || discarded) {
                rows.remove();
                purged++;
            }
        }
        return purged;
    }

    /**
     * Returns how often the rows of an event were claimed.
     *
     * @param eventId the event id
     * @return the attempts of its rows
     */
    public synchronized int attempts(String eventId) {
        return rows.stream().filter(row -> row.message.eventId().equals(eventId)).mapToInt(row -> row.attempts).sum();
    }

    /**
     * Finds a command in the outbox, as the sender's bus does for its status (standard-link plan point 7).
     *
     * @param commandId the command id
     * @return its row, or empty when the outbox holds no such command
     */
    public synchronized Optional<SentCommand> sentCommand(String commandId) {
        return rows.stream()
            .filter(row -> "COMMAND".equals(row.message.messageKind()) && row.message.messageId().equals(commandId))
            .findFirst()
            .map(row -> new SentCommand(commandId, row.message.messageType(), row.status.name(),
                row.message.tenantId(), row.errorCode,
                row.status == Status.PUBLISHED ? row.publishedAt : row.message.occurredAt()));
    }

    /** Whether an earlier row of the same type and partition key waits for its retry or is in flight. */
    private boolean waitsBehind(Row row, OffsetDateTime now) {
        for (Row earlier : rows) {
            if (earlier == row) {
                return false;
            }
            boolean sameLine = earlier.message.partitionKey().equals(row.message.partitionKey())
                && earlier.message.messageType().equals(row.message.messageType());
            boolean waiting = earlier.status == Status.PENDING && earlier.availableAt.isAfter(now);
            boolean inFlight = earlier.status == Status.IN_FLIGHT && !earlier.claimUntil.isBefore(now);
            boolean open = earlier.status == Status.PENDING || earlier.status == Status.IN_FLIGHT;
            boolean dueLater = open && earlier.availableAt.isAfter(row.availableAt);
            if (sameLine && (waiting || inFlight || dueLater)) {
                return true;
            }
        }
        return false;
    }

    private Row claimedBy(String relayOwner, String messageId) {
        for (Row row : rows) {
            if (row.message.messageId().equals(messageId)) {
                if (row.status != Status.IN_FLIGHT || !relayOwner.equals(row.claimedBy)) {
                    throw new IllegalStateException("the claim of " + messageId + " was lost");
                }
                return row;
            }
        }
        throw new IllegalStateException("no outbox row " + messageId);
    }

    private static final class Row {

        private final CanonicalOutboxMessage message;
        private final long seq;
        private Status status = Status.PENDING;
        private OffsetDateTime availableAt = OffsetDateTime.MIN;
        private OffsetDateTime claimUntil;
        private String claimedBy;
        private String errorCode;
        private int attempts;
        private OffsetDateTime publishedAt;

        private Row(CanonicalOutboxMessage message, long seq) {
            this.message = message;
            this.seq = seq;
        }

        private CanonicalOutboxMessage claimed() {
            return new CanonicalOutboxMessage(message.messageId(), message.eventId(), message.messageKind(),
                message.messageType(), message.schemaVersion(), message.reliability(), message.producerPluginId(),
                message.scope(), message.tenantId(), message.partitionKey(), message.occurredAt(), message.correlationId(),
                message.causationId(), message.traceparent(), message.tracestate(), message.payload(), attempts);
        }
    }
}
