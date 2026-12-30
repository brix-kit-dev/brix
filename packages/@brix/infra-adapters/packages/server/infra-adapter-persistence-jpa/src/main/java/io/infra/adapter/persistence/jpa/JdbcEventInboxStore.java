/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.infra.adapter.persistence.jpa;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.runtime.orchestrator.event.EventInboxStore;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * Each owner's persistent event inbox, the {@code data.inbox} table of its manifest (root
 * BRX-RS-MESSAGE-023, MESSAGE-025).
 *
 * <p>The receipt is written on the owner's current transaction, the one the runtime opened for the
 * delivery, so it commits or rolls back with what the handler does, or the one it opened to record
 * that an operator discarded the message. The primary key {@code (handler_id, message_id)} tells a
 * duplicate from a first delivery. While another transaction that nobody can see yet has the same
 * receipt, such as one whose commit was given up without an answer, the insert waits for it, and
 * then says that the message was handled.</p>
 */
final class JdbcEventInboxStore implements EventInboxStore {

    private static final Pattern TABLE = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    private final OwnerDirectory owners;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    JdbcEventInboxStore(OwnerDirectory owners, DataSource dataSource, Clock clock) {
        this.owners = Objects.requireNonNull(owners, "owners must not be null");
        this.jdbc = PlatformStatements.on(dataSource);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public boolean insertProcessed(String ownerId, String handlerId, CanonicalOutboxMessage message) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The inbox of " + ownerId + " is written only inside the owner's transaction");
        }
        String table = inboxOf(ownerId);
        Timestamp now = Timestamp.from(clock.instant());
        // Without ON CONFLICT a duplicate would abort the whole transaction on PostgreSQL.
        return jdbc.update("INSERT INTO " + table + " (handler_id, message_id, message_kind, message_type, schema_version,"
                + " tenant_id, status, processed_at, created_at) VALUES (?, ?, ?, ?, ?, ?, 'PROCESSED', ?, ?)"
                + " ON CONFLICT DO NOTHING",
            handlerId, message.eventId(), message.messageKind(), message.messageType(), message.schemaVersion(),
            message.tenantId(), now, now) > 0;
    }

    @Override
    public Optional<OffsetDateTime> processedAt(String ownerId, String handlerId, String eventId) {
        return jdbc.query("SELECT processed_at FROM " + inboxOf(ownerId) + " WHERE handler_id = ? AND message_id = ?",
            row -> row.next()
                ? Optional.of(OffsetDateTime.ofInstant(row.getTimestamp(1).toInstant(), ZoneOffset.UTC))
                : Optional.<OffsetDateTime>empty(),
            handlerId, eventId);
    }

    private String inboxOf(String ownerId) {
        return owners.inboxOf(ownerId)
            .filter(name -> TABLE.matcher(name).matches())
            .orElseThrow(() -> new IllegalStateException(ownerId + " declares no data.inbox for its deliveries"));
    }

    @Override
    public List<String> tables() {
        return owners.ownerIds().stream()
            .map(owners::inboxOf)
            .flatMap(Optional::stream)
            .filter(name -> TABLE.matcher(name).matches())
            .distinct()
            .toList();
    }

    @Override
    public int purge(String table, OffsetDateTime processedBefore, int limit) {
        if (!tables().contains(table)) {
            throw new IllegalArgumentException("Not an owner inbox: " + table);
        }
        return ExpiredRecords.delete(jdbc, table, ExpiredRecords.INBOX_KEY, "processed_at", processedBefore, limit);
    }
}
