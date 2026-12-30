/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.outbox;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxBacklogSnapshot;
import io.runtime.orchestrator.outbox.OutboxMessageState;
import io.runtime.orchestrator.outbox.OutboxMessageStore;
import io.runtime.orchestrator.outbox.OutboxSearch;
import io.runtime.orchestrator.outbox.ParkedOutboxMessage;
import io.runtime.orchestrator.outbox.StoredOutboxMessage;

/**
 * JDBC-backed canonical outbox store for the L2B relay.
 *
 * <p>The store operates only on the configured canonical outbox table. It uses
 * conditional updates for claim ownership so multiple relay instances cannot
 * own the same active lease. A parked row keeps the time it was parked in
 * {@code available_at}; nothing claims it until it is replayed.</p>
 *
 * <p>Messages leave in the order the database numbered them ({@code seq}, an identity column of the
 * canonical table), not by the producers' clocks. A message is claimed only while every earlier message
 * of its type and partition key that is still pending or in flight belongs to the same claim; the claim UPDATE
 * checks this itself, so two relays cannot split these between them (root BRX-RS-MESSAGE-027). A claim does not
 * choose rows by their reliability. A claimed row that does not form a canonical message, holds a BEST_EFFORT one,
 * which never goes through an outbox, or names another producer than the plugin the outbox belongs to, is parked with
 * {@value #ERROR_INVALID_ROW} instead of failing the claim; until then it holds the later messages of its type and key
 * back as any other.</p>
 *
 * <p>A claim and a purge never wait for a row another transaction has locked, such as a message another relay is
 * claiming: they leave it out. The other one deals with it, or the next pass does.</p>
 *
 * @author Brix Platform Authors
 * @since 3.0.10
 */
public final class JdbcOutboxMessageStore implements OutboxMessageStore {

    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_IN_FLIGHT = "IN_FLIGHT";
    private static final String STATUS_PUBLISHED = "PUBLISHED";
    private static final String STATUS_PARKED = "PARKED";
    private static final String STATUS_DISCARDED = "DISCARDED";

    /** Error code of a claimed row that is not a canonical message the runtime writes to an outbox. */
    public static final String ERROR_INVALID_ROW = "OUTBOX_INVALID_ROW";

    /** The reliabilities of the messages in an outbox, as the platform's outbox checks (root BRX-RS-MESSAGE-026). */
    private static final Set<String> OUTBOX_RELIABILITIES = Set.of("CRITICAL", "STANDARD");

    /** A claim reads this many times its batch, so four relays that claim at the same moment each find a batch. */
    private static final int CANDIDATES_PER_MESSAGE = 4;

    private static final Logger log = LoggerFactory.getLogger(JdbcOutboxMessageStore.class);

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final String tableName;
    private final String ownerId;

    /**
     * Creates a JDBC outbox store.
     *
     * @param jdbcTemplate JDBC template
     * @param transactionTemplate transaction template
     * @param tableName canonical outbox table name
     * @param ownerId the plugin the outbox belongs to, which has produced every message in it
     */
    public JdbcOutboxMessageStore(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            String tableName,
            String ownerId) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.transactionTemplate = Objects.requireNonNull(transactionTemplate, "transactionTemplate must not be null");
        this.tableName = validateTableName(tableName);
        requireText(ownerId, "ownerId");
        this.ownerId = ownerId;
    }

    @Override
    public List<CanonicalOutboxMessage> claimDue(
            String relayOwner,
            OffsetDateTime now,
            Duration leaseDuration,
            int batchSize,
            Set<String> leftOutTypes) {
        Objects.requireNonNull(leftOutTypes, "leftOutTypes must not be null");
        String types = String.join(", ", Collections.nCopies(leftOutTypes.size(), "?"));
        return claim(relayOwner, now, leaseDuration, batchSize,
            leftOutTypes.isEmpty() ? "" : "AND m.message_type NOT IN (" + types + ")", leftOutTypes);
    }

    @Override
    public List<CanonicalOutboxMessage> claimDueOf(
            String relayOwner,
            OffsetDateTime now,
            Duration leaseDuration,
            int batchSize,
            String messageType) {
        requireText(messageType, "messageType");
        return claim(relayOwner, now, leaseDuration, batchSize, "AND m.message_type = ?", Set.of(messageType));
    }

    private List<CanonicalOutboxMessage> claim(
            String relayOwner,
            OffsetDateTime now,
            Duration leaseDuration,
            int batchSize,
            String ofTheseTypes,
            Set<String> types) {
        requireRelayOwner(relayOwner);
        Objects.requireNonNull(now, "now must not be null");
        Objects.requireNonNull(leaseDuration, "leaseDuration must not be null");
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be positive");
        }
        List<Object> arguments = new ArrayList<>(List.of(STATUS_IN_FLIGHT, STATUS_PENDING, STATUS_IN_FLIGHT));
        arguments.addAll(types);
        arguments.addAll(List.of(STATUS_PENDING, timestamp(now), STATUS_IN_FLIGHT, timestamp(now), timestamp(now),
            batchSize * CANDIDATES_PER_MESSAGE));
        return transactionTemplate.execute(status -> {
            // A message stays behind an earlier one of its type and partition key that waits for its retry or is in
            // flight (root BRX-RS-MESSAGE-027); no order is promised across types. What has been due longest goes first, so
            // a message that waited does not keep the others from their turn; a message due before an earlier one of its
            // type and key waits for that one, or a backlog of these would fill the batch without the earlier one that has
            // to leave first.
            // One pass over what waits finds them: compared with every earlier one of its key, a backlog of few keys costs
            // the database more than a statement may take, and nothing leaves any more. It does not lock, which would
            // cost the same.
            List<Candidate> candidates = jdbcTemplate.query("""
                SELECT w.message_id, w.partition_key, w.message_type, w.seq
                  FROM (
                        SELECT m.message_id, m.partition_key, m.message_type, m.seq, m.status, m.available_at, m.claim_until,
                               MAX(m.available_at) OVER earlier AS due_before,
                               MAX(CASE WHEN m.status = ? THEN m.claim_until END) OVER earlier AS claimed_before
                          FROM %1$s m
                         WHERE m.status IN (?, ?)
                           %2$s
                        WINDOW earlier AS (PARTITION BY m.partition_key, m.message_type ORDER BY m.seq
                               ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING)
                       ) w
                 WHERE (
                        (w.status = ? AND w.available_at <= ?)
                     OR (w.status = ? AND w.claim_until < ?)
                   )
                   AND (w.due_before IS NULL OR w.due_before <= w.available_at)
                   AND (w.claimed_before IS NULL OR w.claimed_before < ?)
                 ORDER BY w.available_at, w.seq
                 LIMIT ?
                """.formatted(tableName, ofTheseTypes),
                (rs, rowNum) -> new Candidate(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4)),
                arguments.toArray());
            List<CanonicalOutboxMessage> claimed = new ArrayList<>();
            OffsetDateTime claimUntil = now.plus(leaseDuration);
            for (Candidate candidate : candidates) {
                if (claimed.size() == batchSize) {
                    break;
                }
                // A message another transaction has locked is left out, not waited for: relays that claim at the same
                // moment, each in an order of its own, would deadlock. Every earlier message of the type and key that is
                // still pending or in flight must be ours already: another relay may hold one that this transaction cannot
                // see as claimed yet.
                int updated = jdbcTemplate.update("""
                    UPDATE %1$s
                       SET status = ?,
                           claim_owner = ?,
                           claim_until = ?,
                           attempt_count = attempt_count + 1
                     WHERE message_id = (SELECT message_id FROM %1$s WHERE message_id = ? FOR UPDATE SKIP LOCKED)
                       AND (
                            (status = ? AND available_at <= ?)
                         OR (status = ? AND claim_until < ?)
                       )
                       AND NOT EXISTS (
                            SELECT 1
                              FROM %1$s e
                             WHERE e.partition_key = ?
                               AND e.message_type = ?
                               AND e.seq < ?
                               AND e.status IN (?, ?)
                               AND NOT (e.status = ? AND e.claim_owner = ?)
                       )
                    """.formatted(tableName),
                    STATUS_IN_FLIGHT,
                    relayOwner,
                    timestamp(claimUntil),
                    candidate.messageId(),
                    STATUS_PENDING,
                    timestamp(now),
                    STATUS_IN_FLIGHT,
                    timestamp(now),
                    candidate.partitionKey(),
                    candidate.messageType(),
                    candidate.seq(),
                    STATUS_PENDING,
                    STATUS_IN_FLIGHT,
                    STATUS_IN_FLIGHT,
                    relayOwner);
                if (updated == 1) {
                    CanonicalOutboxMessage message = loadClaimed(relayOwner, candidate.messageId(), now);
                    if (message != null) {
                        claimed.add(message);
                    }
                }
            }
            return claimed;
        });
    }

    @Override
    public void markPublished(String relayOwner, String messageId, OffsetDateTime publishedAt) {
        requireRelayOwner(relayOwner);
        requireText(messageId, "messageId");
        Objects.requireNonNull(publishedAt, "publishedAt must not be null");
        int updated = jdbcTemplate.update("""
            UPDATE %s
               SET status = ?,
                   published_at = ?,
                   last_error_code = NULL
             WHERE message_id = ?
               AND status = ?
               AND claim_owner = ?
            """.formatted(tableName),
            STATUS_PUBLISHED,
            timestamp(publishedAt),
            messageId,
            STATUS_IN_FLIGHT,
            relayOwner);
        requireUpdated(updated, messageId);
    }

    @Override
    public void releaseForRetry(String relayOwner, String messageId, OffsetDateTime availableAt, String errorCode) {
        requireRelayOwner(relayOwner);
        requireText(messageId, "messageId");
        requireText(errorCode, "errorCode");
        Objects.requireNonNull(availableAt, "availableAt must not be null");
        int updated = jdbcTemplate.update("""
            UPDATE %s
               SET status = ?,
                   available_at = ?,
                   claim_owner = NULL,
                   claim_until = NULL,
                   last_error_code = ?
             WHERE message_id = ?
               AND status = ?
               AND claim_owner = ?
            """.formatted(tableName),
            STATUS_PENDING,
            timestamp(availableAt),
            errorCode,
            messageId,
            STATUS_IN_FLIGHT,
            relayOwner);
        requireUpdated(updated, messageId);
    }

    @Override
    public void releaseUntried(String relayOwner, String messageId) {
        requireRelayOwner(relayOwner);
        requireText(messageId, "messageId");
        int updated = jdbcTemplate.update("""
            UPDATE %s
               SET status = ?,
                   claim_owner = NULL,
                   claim_until = NULL,
                   attempt_count = CASE WHEN attempt_count > 0 THEN attempt_count - 1 ELSE 0 END
             WHERE message_id = ?
               AND status = ?
               AND claim_owner = ?
            """.formatted(tableName),
            STATUS_PENDING,
            messageId,
            STATUS_IN_FLIGHT,
            relayOwner);
        requireUpdated(updated, messageId);
    }

    @Override
    public void releaseWaiting(String relayOwner, String messageId, OffsetDateTime availableAt, String errorCode) {
        requireRelayOwner(relayOwner);
        requireText(messageId, "messageId");
        Objects.requireNonNull(availableAt, "availableAt must not be null");
        requireText(errorCode, "errorCode");
        int updated = jdbcTemplate.update("""
            UPDATE %s
               SET status = ?,
                   available_at = ?,
                   last_error_code = ?,
                   claim_owner = NULL,
                   claim_until = NULL,
                   attempt_count = CASE WHEN attempt_count > 0 THEN attempt_count - 1 ELSE 0 END
             WHERE message_id = ?
               AND status = ?
               AND claim_owner = ?
            """.formatted(tableName),
            STATUS_PENDING,
            timestamp(availableAt),
            errorCode,
            messageId,
            STATUS_IN_FLIGHT,
            relayOwner);
        requireUpdated(updated, messageId);
    }

    @Override
    public void park(String relayOwner, String messageId, String errorCode, OffsetDateTime parkedAt) {
        requireRelayOwner(relayOwner);
        requireText(messageId, "messageId");
        requireText(errorCode, "errorCode");
        Objects.requireNonNull(parkedAt, "parkedAt must not be null");
        int updated = jdbcTemplate.update("""
            UPDATE %s
               SET status = ?,
                   available_at = ?,
                   claim_owner = NULL,
                   claim_until = NULL,
                   last_error_code = ?
             WHERE message_id = ?
               AND status = ?
               AND claim_owner = ?
            """.formatted(tableName),
            STATUS_PARKED,
            timestamp(parkedAt),
            errorCode,
            messageId,
            STATUS_IN_FLIGHT,
            relayOwner);
        requireUpdated(updated, messageId);
    }

    @Override
    public OutboxBacklogSnapshot readBacklog(OffsetDateTime now) {
        Objects.requireNonNull(now, "now must not be null");
        Long pending = countStatus(STATUS_PENDING);
        Long inFlight = countStatus(STATUS_IN_FLIGHT);
        Long parked = countStatus(STATUS_PARKED);
        Duration oldestPending = oldestAge(STATUS_PENDING, now);
        Duration oldestInFlight = oldestAge(STATUS_IN_FLIGHT, now);
        return new OutboxBacklogSnapshot(
            pending != null ? pending : 0L,
            inFlight != null ? inFlight : 0L,
            parked != null ? parked : 0L,
            oldestPending,
            oldestPending.compareTo(oldestInFlight) > 0 ? oldestPending : oldestInFlight);
    }

    private Duration oldestAge(String status, OffsetDateTime now) {
        OffsetDateTime oldest = jdbcTemplate.query("""
            SELECT MIN(created_at)
              FROM %s
             WHERE status = ?
            """.formatted(tableName), rs -> rs.next() ? offsetDateTime(rs, 1) : null, status);
        return oldest == null ? Duration.ZERO : Duration.between(oldest, now);
    }

    @Override
    public List<ParkedOutboxMessage> listParked(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        return jdbcTemplate.query("""
            SELECT event_id, message_id, message_type, schema_version, producer_plugin_id, tenant_id,
                   attempt_count, last_error_code, occurred_at, available_at
              FROM %s
             WHERE status = ?
             ORDER BY available_at, message_id
             LIMIT ?
            """.formatted(tableName), (rs, rowNum) -> new ParkedOutboxMessage(
                rs.getString("event_id"),
                rs.getString("message_id"),
                rs.getString("message_type"),
                rs.getString("schema_version"),
                rs.getString("producer_plugin_id"),
                tenantId(rs),
                rs.getInt("attempt_count"),
                rs.getString("last_error_code"),
                offsetDateTime(rs, "occurred_at"),
                offsetDateTime(rs, "available_at")),
            STATUS_PARKED,
            limit);
    }

    @Override
    public boolean replayParked(String eventId, OffsetDateTime now) {
        requireText(eventId, "eventId");
        Objects.requireNonNull(now, "now must not be null");
        return jdbcTemplate.update("""
            UPDATE %s
               SET status = ?,
                   available_at = ?,
                   attempt_count = 0,
                   last_error_code = NULL
             WHERE event_id = ?
               AND status = ?
            """.formatted(tableName),
            STATUS_PENDING,
            timestamp(now),
            eventId,
            STATUS_PARKED) > 0;
    }

    @Override
    public Optional<OutboxMessageState> find(String eventId) {
        requireText(eventId, "eventId");
        return jdbcTemplate.query("SELECT status, published_at FROM %s WHERE event_id = ? ORDER BY seq DESC"
                .formatted(tableName),
            rs -> rs.next()
                ? Optional.of(new OutboxMessageState(rs.getString(1), offsetDateTime(rs, 2)))
                : Optional.<OutboxMessageState>empty(),
            eventId);
    }

    @Override
    public String ownerId() {
        return ownerId;
    }

    @Override
    public List<StoredOutboxMessage> latest(OutboxSearch search, int limit) {
        Objects.requireNonNull(search, "search must not be null");
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        List<String> conditions = new ArrayList<>();
        List<Object> arguments = new ArrayList<>();
        if (search.messageType() != null) {
            conditions.add("message_type = ?");
            arguments.add(search.messageType());
        }
        if (!search.statuses().isEmpty()) {
            conditions.add("status IN (" + String.join(", ", Collections.nCopies(search.statuses().size(), "?")) + ")");
            arguments.addAll(search.statuses());
        }
        if (search.eventId() != null) {
            conditions.add("event_id = ?");
            arguments.add(search.eventId());
        }
        if (search.createdBefore() != null) {
            conditions.add("created_at < ?");
            arguments.add(timestamp(search.createdBefore()));
        }
        if (search.seqBelow() != null) {
            conditions.add("seq < ?");
            arguments.add(search.seqBelow());
        }
        arguments.add(limit);
        return jdbcTemplate.query("""
            SELECT seq, event_id, message_kind, message_type, schema_version, producer_plugin_id, tenant_id, status,
                   created_at, published_at, available_at, attempt_count, last_error_code, traceparent
              FROM %s
             %s
             ORDER BY seq DESC
             LIMIT ?
            """.formatted(tableName, conditions.isEmpty() ? "" : "WHERE " + String.join(" AND ", conditions)),
            (rs, rowNum) -> new StoredOutboxMessage(
                rs.getLong("seq"),
                rs.getString("event_id"),
                rs.getString("message_kind"),
                rs.getString("message_type"),
                rs.getString("schema_version"),
                rs.getString("producer_plugin_id"),
                tenantId(rs),
                rs.getString("status"),
                offsetDateTime(rs, "created_at"),
                offsetDateTime(rs, "published_at"),
                offsetDateTime(rs, "available_at"),
                rs.getInt("attempt_count"),
                rs.getString("last_error_code"),
                rs.getString("traceparent")),
            arguments.toArray());
    }

    @Override
    public Optional<String> payload(String eventId) {
        requireText(eventId, "eventId");
        return jdbcTemplate.query("SELECT payload FROM %s WHERE event_id = ? ORDER BY seq DESC LIMIT 1"
                .formatted(tableName),
            rs -> rs.next() ? Optional.of(rs.getString(1)) : Optional.<String>empty(),
            eventId);
    }

    @Override
    public boolean discardParked(String eventId, OffsetDateTime now) {
        requireText(eventId, "eventId");
        Objects.requireNonNull(now, "now must not be null");
        return jdbcTemplate.update("""
            UPDATE %s
               SET status = ?,
                   available_at = ?
             WHERE event_id = ?
               AND status = ?
            """.formatted(tableName),
            STATUS_DISCARDED,
            timestamp(now),
            eventId,
            STATUS_PARKED) > 0;
    }

    @Override
    public boolean republish(String eventId, OffsetDateTime now, OffsetDateTime publishedSince) {
        requireText(eventId, "eventId");
        Objects.requireNonNull(now, "now must not be null");
        Objects.requireNonNull(publishedSince, "publishedSince must not be null");
        return jdbcTemplate.update("""
            UPDATE %s
               SET status = ?,
                   available_at = ?,
                   attempt_count = 0,
                   claim_owner = NULL,
                   claim_until = NULL,
                   published_at = NULL,
                   last_error_code = ?
             WHERE event_id = ?
               AND status = ?
               AND published_at >= ?
            """.formatted(tableName),
            STATUS_PENDING,
            timestamp(now),
            "REPUBLISHED",
            eventId,
            STATUS_PUBLISHED,
            timestamp(publishedSince)) > 0;
    }

    @Override
    public int purge(OffsetDateTime before, int limit) {
        Objects.requireNonNull(before, "before must not be null");
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        // The WITH makes the database choose the rows once. Without it, it may choose again for each row of a small table,
        // skip those it has just deleted, and so delete more than the limit.
        return jdbcTemplate.update("""
            DELETE FROM %1$s
             WHERE message_id IN (
                WITH expired AS (
                    SELECT message_id
                      FROM %1$s
                     WHERE (status = ? AND published_at < ?)
                        OR (status = ? AND available_at < ?)
                     LIMIT ?
                       FOR UPDATE SKIP LOCKED)
                SELECT message_id FROM expired)
            """.formatted(tableName),
            STATUS_PUBLISHED,
            timestamp(before),
            STATUS_DISCARDED,
            timestamp(before),
            limit);
    }

    private CanonicalOutboxMessage loadClaimed(String relayOwner, String messageId, OffsetDateTime now) {
        try {
            CanonicalOutboxMessage message = jdbcTemplate.queryForObject("""
                SELECT message_id, event_id, message_kind, message_type, schema_version,
                       reliability, producer_plugin_id, scope, tenant_id, partition_key,
                       occurred_at, correlation_id, causation_id, traceparent, tracestate,
                       payload, attempt_count
                  FROM %s
                 WHERE message_id = ?
                   AND status = ?
                   AND claim_owner = ?
                """.formatted(tableName), this::mapMessage, messageId, STATUS_IN_FLIGHT, relayOwner);
            if (message != null && !OUTBOX_RELIABILITIES.contains(message.reliability())) {
                throw new IllegalArgumentException("reliability must be CRITICAL or STANDARD in an outbox, not "
                    + message.reliability() + ": a BEST_EFFORT event goes to its sender without one (root"
                    + " BRX-RS-MESSAGE-033, item 1)");
            }
            if (message != null && !ownerId.equals(message.producerPluginId())) {
                throw new IllegalArgumentException("producer_plugin_id must be " + ownerId
                    + ", the plugin this outbox belongs to");
            }
            return message;
        } catch (IllegalArgumentException | NullPointerException invalid) {
            // A row that is not a canonical message the runtime writes to an outbox is parked: the exception would
            // roll back every claim of this outbox.
            jdbcTemplate.update("""
                UPDATE %s
                   SET status = ?,
                       available_at = ?,
                       claim_owner = NULL,
                       claim_until = NULL,
                       last_error_code = ?
                 WHERE message_id = ?
                   AND claim_owner = ?
                """.formatted(tableName),
                STATUS_PARKED,
                timestamp(now),
                ERROR_INVALID_ROW,
                messageId,
                relayOwner);
            log.warn("event=outbox.parked table={} message_id={} code={}", tableName, messageId, ERROR_INVALID_ROW,
                invalid);
            return null;
        }
    }

    private CanonicalOutboxMessage mapMessage(ResultSet rs, int rowNum) throws SQLException {
        Long tenantId = tenantId(rs);
        return new CanonicalOutboxMessage(
            rs.getString("message_id"),
            rs.getString("event_id"),
            rs.getString("message_kind"),
            rs.getString("message_type"),
            rs.getString("schema_version"),
            rs.getString("reliability"),
            rs.getString("producer_plugin_id"),
            rs.getString("scope"),
            tenantId,
            rs.getString("partition_key"),
            offsetDateTime(rs, "occurred_at"),
            rs.getString("correlation_id"),
            rs.getString("causation_id"),
            rs.getString("traceparent"),
            rs.getString("tracestate"),
            rs.getString("payload"),
            rs.getInt("attempt_count"));
    }

    private static Long tenantId(ResultSet rs) throws SQLException {
        long tenantId = rs.getLong("tenant_id");
        return rs.wasNull() ? null : tenantId;
    }

    private Long countStatus(String status) {
        return jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM %s WHERE status = ?".formatted(tableName),
            Long.class,
            status);
    }

    private static String validateTableName(String tableName) {
        requireText(tableName, "tableName");
        if (!tableName.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("tableName must be a simple SQL identifier");
        }
        return tableName;
    }

    private static void requireRelayOwner(String relayOwner) {
        requireText(relayOwner, "relayOwner");
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private static void requireUpdated(int updated, String messageId) {
        if (updated != 1) {
            throw new IllegalStateException("No active relay claim for message: " + messageId);
        }
    }

    private static Timestamp timestamp(OffsetDateTime value) {
        return Timestamp.from(value.toInstant());
    }

    private static OffsetDateTime offsetDateTime(ResultSet rs, String column) throws SQLException {
        Timestamp timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : OffsetDateTime.ofInstant(timestamp.toInstant(), ZoneOffset.UTC);
    }

    private static OffsetDateTime offsetDateTime(ResultSet rs, int column) throws SQLException {
        Timestamp timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : OffsetDateTime.ofInstant(timestamp.toInstant(), ZoneOffset.UTC);
    }

    private record Candidate(String messageId, String partitionKey, String messageType, long seq) {
    }

}
