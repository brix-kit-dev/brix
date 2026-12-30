/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxBacklogSnapshot;
import io.runtime.orchestrator.outbox.OutboxMessageState;
import io.runtime.orchestrator.outbox.OutboxMessageStore;
import io.runtime.orchestrator.outbox.OutboxSearch;
import io.runtime.orchestrator.outbox.ParkedOutboxMessage;
import io.runtime.orchestrator.outbox.StoredOutboxMessage;

/**
 * The JDBC outbox store, on H2 in PostgreSQL mode, or on PostgreSQL itself when {@code BRIX_P0_POSTGRES_URL},
 * {@code BRIX_P0_POSTGRES_USER} and {@code BRIX_P0_POSTGRES_PASSWORD} point at a throwaway database; each test then
 * works in a table of its own and drops it.
 */
class JdbcOutboxMessageStoreTest {

    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-07-28T01:00:00Z");

    private final ExecutorService otherRelay = Executors.newSingleThreadExecutor();
    private JdbcTemplate jdbcTemplate;
    private TransactionTemplate transactions;
    private JdbcOutboxMessageStore store;
    private String table;

    @BeforeEach
    void setUp() {
        String postgresUrl = System.getenv("BRIX_P0_POSTGRES_URL");
        DriverManagerDataSource dataSource = postgresUrl == null || postgresUrl.isBlank()
            ? new DriverManagerDataSource(
                "jdbc:h2:mem:outbox_" + System.nanoTime()
                    + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
                "sa",
                "")
            : new DriverManagerDataSource(postgresUrl, System.getenv("BRIX_P0_POSTGRES_USER"),
                System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        jdbcTemplate = new JdbcTemplate(dataSource);
        org.springframework.jdbc.datasource.DataSourceTransactionManager transactionManager =
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource);
        table = "outbox_test_" + Long.toHexString(System.nanoTime());
        transactions = new TransactionTemplate(transactionManager);
        store = new JdbcOutboxMessageStore(jdbcTemplate, transactions, table, "platform-tenant");
        jdbcTemplate.execute("""
            CREATE TABLE %s (
                message_id VARCHAR(64) PRIMARY KEY,
                seq BIGINT GENERATED ALWAYS AS IDENTITY,
                event_id VARCHAR(64) NOT NULL,
                message_kind VARCHAR(20) NOT NULL,
                message_type VARCHAR(128) NOT NULL,
                event_type VARCHAR(128) NOT NULL,
                schema_version VARCHAR(16) NOT NULL,
                reliability VARCHAR(20) NOT NULL,
                producer_plugin_id VARCHAR(128) NOT NULL,
                scope VARCHAR(20) NOT NULL,
                tenant_id BIGINT,
                partition_key VARCHAR(128) NOT NULL,
                occurred_at TIMESTAMP NOT NULL,
                correlation_id VARCHAR(128) NOT NULL,
                causation_id VARCHAR(128),
                traceparent VARCHAR(128),
                tracestate VARCHAR(512),
                payload TEXT NOT NULL,
                status VARCHAR(20) NOT NULL,
                available_at TIMESTAMP NOT NULL,
                attempt_count INTEGER NOT NULL,
                claim_owner VARCHAR(128),
                claim_until TIMESTAMP,
                published_at TIMESTAMP,
                last_error_code VARCHAR(128),
                created_at TIMESTAMP NOT NULL
            )
            """.formatted(table));
        jdbcTemplate.execute("CREATE INDEX " + table + "_key ON " + table + " (partition_key, seq)");
    }

    @AfterEach
    void dropTable() {
        otherRelay.shutdownNow();
        jdbcTemplate.execute("DROP TABLE IF EXISTS " + table);
    }

    @Test
    void aMessageWaitsBehindAnEarlierMessageOfItsKeyThatWaitsForItsRetry() {
        // Root BRX-RS-MESSAGE-027: the events of one type and partition key leave in their order.
        insert("a", "PENDING", 1, NOW.plusSeconds(30), null, "key-1", NOW.minusSeconds(30));
        insert("b", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(20));
        insert("c", "PENDING", 0, NOW.minusSeconds(1), null, "key-2", NOW.minusSeconds(10));

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());

        assertEquals(List.of("c"), claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
    }

    @Test
    void whatHasBeenDueLongestIsClaimedFirst() {
        // Standard-link plan §10.28, D87: a message that waited goes behind the messages already due. Otherwise the oldest
        // message of a type the broker partly refuses would take every try.
        insert("a", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(30));
        insert("b", "PENDING", 0, NOW.minusSeconds(20), null, "key-2", NOW.minusSeconds(20));

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 1, Set.of());

        assertEquals(List.of("b"), claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
    }

    @Test
    void aBacklogOfAKeyDueBeforeItsEarlierMessageDoesNotFillTheBatch() {
        // Those messages cannot leave before the earlier one, so as candidates they would take the batch from it for good.
        insert("a", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(30));
        for (int i = 1; i <= 10; i++) {
            insert("b-" + i, "PENDING", 0, NOW.minusSeconds(40), null, "key-1", NOW.minusSeconds(29));
        }
        insert("e", "PENDING", 0, NOW.minusSeconds(20), null, "key-2", NOW.minusSeconds(26));

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 2, Set.of());

        assertEquals(List.of("e", "a"), claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
        store.markPublished("relay-a", "a", NOW.plusSeconds(1));
        assertEquals(List.of("b-1", "b-2"), store.claimDue("relay-b", NOW.plusSeconds(2), Duration.ofSeconds(30), 2,
            Set.of()).stream()
            .map(CanonicalOutboxMessage::messageId).toList());
    }

    @Test
    void aBacklogBehindAMessageInFlightDoesNotFillTheBatch() {
        // Another relay sends the first one. What waits for it cannot leave, so it must not take the places of the others.
        insert("a", "IN_FLIGHT", 1, NOW.minusSeconds(50), NOW.plusSeconds(20), "key-1", NOW.minusSeconds(30));
        for (int i = 1; i <= 10; i++) {
            insert("b-" + i, "PENDING", 0, NOW.minusSeconds(40), null, "key-1", NOW.minusSeconds(29));
        }
        insert("e", "PENDING", 0, NOW.minusSeconds(20), null, "key-2", NOW.minusSeconds(26));

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 2, Set.of());

        assertEquals(List.of("e"), claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
    }

    @Test
    void aLargeBacklogOfOneKeyIsClaimedInTime() {
        // Compared with each other, these take the database minutes. It ends a relay's statement after 30 seconds, so
        // nothing would leave any more (item 7 of 22, D403).
        jdbcTemplate.update("""
            INSERT INTO %s (message_id, event_id, message_kind, message_type, event_type, schema_version, reliability,
                producer_plugin_id, scope, partition_key, occurred_at, correlation_id, payload, status, available_at,
                attempt_count, created_at)
            SELECT 'm-' || n, 'event-' || n, 'EVENT', 'Placed', 'Placed', '1.0.0', 'STANDARD', 'platform-tenant', 'PLATFORM', 'key-1',
                   ?, 'corr', '{}', 'PENDING', ?, 0, ?
              FROM generate_series(1, 20000) AS s(n)
             ORDER BY n
            """.formatted(table), timestamp(NOW.minusSeconds(60)), timestamp(NOW.minusSeconds(60)),
            timestamp(NOW.minusSeconds(60)));

        jdbcTemplate.setQueryTimeout(20);

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 3, Set.of());

        assertEquals(List.of("m-1", "m-2", "m-3"), claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
    }

    @Test
    void aTypeLeftOutIsNotClaimedAndTakesNoPlaceInTheBatch() {
        // Standard-link plan §10.28, D87: a backlog of a type the transport refuses does not hold the others back.
        insertTyped("a", "Refused", "key-1", NOW.minusSeconds(30));
        insertTyped("b", "AlsoRefused", "key-2", NOW.minusSeconds(20));
        insertTyped("c", "Taken", "key-3", NOW.minusSeconds(10));

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 1,
            Set.of("Refused", "AlsoRefused"));

        assertEquals(List.of("c"), claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
        assertEquals("PENDING", queryString("status", "a"));
        assertEquals("0", queryString("attempt_count", "a"));
    }

    @Test
    void aMessageThatCannotLeaveHoldsBackOnlyTheLaterOnesOfItsTypeAndKey() {
        // Root BRX-RS-MESSAGE-027 orders the messages of one key within their type; no order is promised across types.
        insertTyped("left-out", "Refused", "key-1", NOW.minusSeconds(40));
        insertTyped("beside-left-out", "Taken", "key-1", NOW.minusSeconds(39));
        insert("retried", "PENDING", 1, NOW.plusSeconds(30), null, "key-2", NOW.minusSeconds(30), "Failing");
        insertTyped("beside-retried", "Taken", "key-2", NOW.minusSeconds(29));
        insertTyped("behind-retried", "Failing", "key-2", NOW.minusSeconds(28));
        insert("in-flight", "IN_FLIGHT", 1, NOW.minusSeconds(5), NOW.plusSeconds(20), "key-3", NOW.minusSeconds(20), "Slow");
        insertTyped("beside-in-flight", "Taken", "key-3", NOW.minusSeconds(19));
        insertTyped("behind-in-flight", "Slow", "key-3", NOW.minusSeconds(18));

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of("Refused"));

        assertEquals(List.of("beside-left-out", "beside-retried", "beside-in-flight"),
            claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
        assertEquals("0", queryString("attempt_count", "behind-retried"));
        assertEquals("0", queryString("attempt_count", "behind-in-flight"));
    }

    @Test
    void aMessageWaitsBehindAnEarlierMessageOfItsKeyThatIsInFlight() {
        insert("a", "IN_FLIGHT", 1, NOW.minusSeconds(5), NOW.plusSeconds(20), "key-1", NOW.minusSeconds(30));
        insert("b", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(20));

        assertEquals(List.of(), store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of()));
    }

    @Test
    void theDueMessagesOfOneTypeAreClaimedInTheirOrderPastTheOthers() {
        // The relay tries a type that Kafka refused by itself (point 7a of the 22).
        insertTyped("other", "Other", "key-1", NOW.minusSeconds(50));
        insertTyped("a-1", "Refused", "key-1", NOW.minusSeconds(40));
        insertTyped("a-2", "Refused", "key-1", NOW.minusSeconds(30));
        insertTyped("waits", "Refused", "key-2", NOW.minusSeconds(20));
        jdbcTemplate.update("UPDATE " + table + " SET available_at = ? WHERE message_id = 'waits'",
            timestamp(NOW.plusSeconds(5)));
        insertTyped("behind", "Refused", "key-2", NOW.minusSeconds(10));

        assertEquals(List.of("a-1"), store.claimDueOf("relay-a", NOW, Duration.ofSeconds(30), 1, "Refused").stream()
            .map(CanonicalOutboxMessage::messageId).toList());
        assertEquals(List.of(), store.claimDueOf("relay-b", NOW, Duration.ofSeconds(30), 10, "Refused"),
            "one stays behind the message in flight, one behind the message that waits");
        assertEquals("PENDING", queryString("status", "other"));
    }

    @Test
    void aParkedMessageHoldsNothingBackOfItsKeyAndLeavesAfterItsLaterMessagesWhenReplayed() {
        // The exception to the order that the events guide names: a parked message no longer holds back the later messages
        // of its type and key, and replayed, it leaves after them.
        insert("a", "PARKED", 6, NOW.minusSeconds(10), null, "key-1", NOW.minusSeconds(30));
        insert("b", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(20));

        List<CanonicalOutboxMessage> first = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());
        store.markPublished("relay-a", "b", NOW.plusSeconds(1));
        assertTrue(store.replayParked("event-a", NOW.plusSeconds(2)));
        List<CanonicalOutboxMessage> second =
            store.claimDue("relay-a", NOW.plusSeconds(3), Duration.ofSeconds(30), 10, Set.of());

        assertEquals(List.of("b"), first.stream().map(CanonicalOutboxMessage::messageId).toList());
        assertEquals(List.of("a"), second.stream().map(CanonicalOutboxMessage::messageId).toList());
    }

    @Test
    void dueMessagesOfOneKeyAreClaimedTogetherInTheOrderTheOutboxRecordedThem() {
        // Kafka design §14 K13: the outbox numbers its messages; the producers' clocks do not decide.
        insert("a", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(20));
        insert("b", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(30));

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());

        assertEquals(List.of("a", "b"), claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
    }

    @Test
    void aRelayDoesNotTakeTheLaterMessageOfAKeyWhileAnotherRelayClaimsTheEarlierOne() throws Exception {
        // Kafka design §14 K12: relay x has claimed "a" but not committed yet; relay b reads "a" as pending, so its
        // candidates are "a" and "b". It must not take "b": "b" would leave before "a".
        assumeTrue(System.getenv("BRIX_P0_POSTGRES_URL") != null, "needs PostgreSQL's row locks and re-checks");
        insert("a", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(20));
        insert("b", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(10));
        DataSource dataSource = jdbcTemplate.getDataSource();
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement claim = other.prepareStatement("UPDATE " + table
                    + " SET status = 'IN_FLIGHT', claim_owner = 'relay-x', claim_until = ?,"
                    + " attempt_count = attempt_count + 1 WHERE message_id = 'a'")) {
                claim.setTimestamp(1, timestamp(NOW.plusSeconds(30)));
                assertEquals(1, claim.executeUpdate());
            }
            Thread committer = new Thread(() -> {
                try {
                    Thread.sleep(500);
                    other.commit();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            committer.start();

            List<CanonicalOutboxMessage> claimed = store.claimDue("relay-b", NOW, Duration.ofSeconds(30), 10, Set.of());

            committer.join();
            assertEquals(List.of(), claimed);
        }
        assertEquals("relay-x", queryString("claim_owner", "a"));
        assertEquals("PENDING", queryString("status", "b"));
        assertEquals("0", queryString("attempt_count", "b"));
    }

    @Test
    void anUnreadableRowIsParkedInsteadOfStoppingTheOutbox() {
        insert("bad", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(20));
        jdbcTemplate.update("UPDATE " + table + " SET correlation_id = '' WHERE message_id = 'bad'");
        insert("good", "PENDING", 0, NOW.minusSeconds(1), null, "key-2", NOW.minusSeconds(10));

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());

        assertEquals(List.of("good"), claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
        assertEquals("PARKED", queryString("status", "bad"));
        assertEquals(JdbcOutboxMessageStore.ERROR_INVALID_ROW, queryString("last_error_code", "bad"));
        assertEquals(null, queryString("claim_owner", "bad"));
    }

    @Test
    void aRowWithoutItsEventIdOrWithAKindOrAScopeTheRuntimeNeverWritesIsParked() {
        // Convergence list point 45n-1 (review item M5): the message id stood in for a blank event id, and any kind and
        // scope were taken; the older outboxes of platform-tenant and platform-identity allowed a GLOBAL scope until
        // point 45o-1.
        insert("no-event-id", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(40));
        jdbcTemplate.update("UPDATE " + table + " SET event_id = '' WHERE message_id = 'no-event-id'");
        insert("global", "PENDING", 0, NOW.minusSeconds(1), null, "key-2", NOW.minusSeconds(30));
        jdbcTemplate.update("UPDATE " + table + " SET scope = 'GLOBAL', tenant_id = NULL WHERE message_id = 'global'");
        insert("lower-kind", "PENDING", 0, NOW.minusSeconds(1), null, "key-3", NOW.minusSeconds(20));
        jdbcTemplate.update("UPDATE " + table + " SET message_kind = 'event' WHERE message_id = 'lower-kind'");
        insert("good", "PENDING", 0, NOW.minusSeconds(1), null, "key-4", NOW.minusSeconds(10));

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());

        assertEquals(List.of("good"), claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
        for (String parked : List.of("no-event-id", "global", "lower-kind")) {
            assertEquals("PARKED", queryString("status", parked), parked);
            assertEquals(JdbcOutboxMessageStore.ERROR_INVALID_ROW, queryString("last_error_code", parked), parked);
        }
    }

    @Test
    void aRowWithAReliabilityTheRuntimeNeverWritesToAnOutboxIsParkedAndHoldsItsKeyBackUntilThen() {
        // Convergence list point 45o-3 (review item M4, 45n-1 review item 1): the claim took only CRITICAL and STANDARD
        // rows, so a row written otherwise stayed pending, named in no log, and the later messages of its key went
        // ahead of it. A BEST_EFFORT event goes to its sender without an outbox (root BRX-RS-MESSAGE-033, item 1).
        insert("lower", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(40));
        jdbcTemplate.update("UPDATE " + table + " SET reliability = 'critical' WHERE message_id = 'lower'");
        insert("best-effort", "PENDING", 0, NOW.plusSeconds(60), null, "key-2", NOW.minusSeconds(30));
        jdbcTemplate.update("UPDATE " + table + " SET reliability = 'BEST_EFFORT' WHERE message_id = 'best-effort'");
        insert("behind-best-effort", "PENDING", 0, NOW.minusSeconds(1), null, "key-2", NOW.minusSeconds(20));
        insert("after-lower", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(10));

        // Due, the row is parked, and the later message of its key leaves in the same pass. Not due yet, the other row
        // keeps the later message of its key behind it, as any message does.
        assertEquals(List.of("after-lower"), claimedAt(NOW));
        assertEquals("PARKED", queryString("status", "lower"));
        assertEquals(JdbcOutboxMessageStore.ERROR_INVALID_ROW, queryString("last_error_code", "lower"));
        assertEquals("PENDING", queryString("status", "best-effort"));
        assertEquals("PENDING", queryString("status", "behind-best-effort"));
        store.markPublished("relay-a", "after-lower", NOW);

        // Once due, it is parked too. The later message came due before it, so it waits for the next pass, as behind
        // any message (standard-link plan §10.28).
        assertEquals(List.of(), claimedAt(NOW.plusSeconds(61)));
        assertEquals("PARKED", queryString("status", "best-effort"));
        assertEquals(JdbcOutboxMessageStore.ERROR_INVALID_ROW, queryString("last_error_code", "best-effort"));
        assertEquals(List.of("behind-best-effort"), claimedAt(NOW.plusSeconds(61)));
    }

    @Test
    void aBacklogBehindARowOfAnotherReliabilityDoesNotFillTheBatch() {
        // Convergence list point 45o-3: behind such a row that is not due yet, the later messages of its key are no
        // candidates, as behind any message; as candidates they would take the batch from the other keys until then.
        insert("best-effort", "PENDING", 0, NOW.plusSeconds(60), null, "key-2", NOW.minusSeconds(50));
        jdbcTemplate.update("UPDATE " + table + " SET reliability = 'BEST_EFFORT' WHERE message_id = 'best-effort'");
        for (int i = 1; i <= 4; i++) {
            insert("b-" + i, "PENDING", 0, NOW.minusSeconds(40), null, "key-2", NOW.minusSeconds(45));
        }
        insert("other", "PENDING", 0, NOW.minusSeconds(20), null, "key-3", NOW.minusSeconds(30));

        assertEquals(List.of("other"), store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 1, Set.of()).stream()
            .map(CanonicalOutboxMessage::messageId).toList());
    }

    @Test
    void aMessageHandedBackUntriedKeepsItsAttemptBudget() {
        insert("a", "PENDING", 2, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(30));
        store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());
        assertEquals("3", queryString("attempt_count", "a"));

        store.releaseUntried("relay-a", "a");

        assertEquals("PENDING", queryString("status", "a"));
        assertEquals("2", queryString("attempt_count", "a"));
        assertEquals(null, queryString("claim_owner", "a"));
        assertThrows(IllegalStateException.class, () -> store.releaseUntried("relay-a", "a"),
            "only a claimed message is handed back");
    }

    @Test
    void aMessageWhoseSubscriberIsDownWaitsWithoutSpendingAnAttemptAndHoldsItsKeyBack() {
        // Kafka design §14 K11: the in-process transport found the subscriber or its database unavailable. The relay
        // hands the message back to wait, and the later message of its key back untried.
        insert("a", "PENDING", 2, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(30));
        insert("b", "PENDING", 0, NOW.minusSeconds(1), null, "key-1", NOW.minusSeconds(20));
        store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());

        store.releaseWaiting("relay-a", "a", NOW.plusSeconds(5), "OWNER_UNAVAILABLE");
        store.releaseUntried("relay-a", "b");

        assertEquals("PENDING", queryString("status", "a"));
        assertEquals("2", queryString("attempt_count", "a"));
        assertEquals("OWNER_UNAVAILABLE", queryString("last_error_code", "a"));
        assertEquals(null, queryString("claim_owner", "a"));
        assertEquals(List.of(), store.claimDue("relay-a", NOW.plusSeconds(1), Duration.ofSeconds(30), 10, Set.of()),
            "neither is due before the wait is over: b stays behind a");
        assertEquals(List.of("a"), store.claimDue("relay-b", NOW.plusSeconds(6), Duration.ofSeconds(30), 10, Set.of())
            .stream().map(CanonicalOutboxMessage::messageId).toList(),
            "b has been due longer than a, so it goes once a has left and not with it");
        assertThrows(IllegalStateException.class,
            () -> store.releaseWaiting("relay-a", "a", NOW.plusSeconds(10), "OWNER_UNAVAILABLE"),
            "only the relay that holds the claim hands it back");
        store.markPublished("relay-b", "a", NOW.plusSeconds(6));
        assertEquals(List.of("b"), store.claimDue("relay-b", NOW.plusSeconds(7), Duration.ofSeconds(30), 10, Set.of())
            .stream().map(CanonicalOutboxMessage::messageId).toList());
    }

    @Test
    void twoRelayOwnersCannotClaimSameActiveLease() {
        insert("m-1", "PENDING", 0, NOW.minusSeconds(10), null);

        List<CanonicalOutboxMessage> first = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());
        List<CanonicalOutboxMessage> second =
            store.claimDue("relay-b", NOW.plusSeconds(1), Duration.ofSeconds(30), 10, Set.of());

        assertEquals(1, first.size());
        assertTrue(second.isEmpty());
        assertEquals("relay-a", queryString("claim_owner", "m-1"));
        assertEquals("IN_FLIGHT", queryString("status", "m-1"));
        assertEquals(1, first.get(0).attemptCount());
    }

    @Test
    void expiredLeaseCanBeReclaimedByAnotherRelay() {
        insert("m-2", "IN_FLIGHT", 1, NOW.minusSeconds(10), NOW.minusSeconds(1));
        jdbcTemplate.update("UPDATE " + table + " SET claim_owner = ? WHERE message_id = ?", "relay-a", "m-2");

        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-b", NOW, Duration.ofSeconds(30), 10, Set.of());

        assertEquals(1, claimed.size());
        assertEquals("relay-b", queryString("claim_owner", "m-2"));
        assertEquals(2, claimed.get(0).attemptCount());
    }

    @Test
    void markPublishedRequiresOwnedInFlightClaim() {
        insert("m-3", "PENDING", 0, NOW.minusSeconds(10), null);

        assertThrows(IllegalStateException.class, () -> store.markPublished("relay-a", "m-3", NOW));

        store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());
        store.markPublished("relay-a", "m-3", NOW.plusSeconds(1));

        assertEquals("PUBLISHED", queryString("status", "m-3"));
        assertEquals(null, queryString("last_error_code", "m-3"));
    }

    @Test
    void retryAndParkingClearActiveLease() {
        insert("m-4", "PENDING", 0, NOW.minusSeconds(10), null);
        insert("m-5", "PENDING", 0, NOW.minusSeconds(10), null);

        store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());
        store.releaseForRetry("relay-a", "m-4", NOW.plusSeconds(5), "KAFKA_TIMEOUT");
        store.park("relay-a", "m-5", "SCHEMA_INCOMPATIBLE", NOW.plusSeconds(1));

        assertEquals("PENDING", queryString("status", "m-4"));
        assertEquals("KAFKA_TIMEOUT", queryString("last_error_code", "m-4"));
        assertEquals(null, queryString("claim_owner", "m-4"));
        assertEquals("PARKED", queryString("status", "m-5"));
        assertEquals("SCHEMA_INCOMPATIBLE", queryString("last_error_code", "m-5"));
        assertEquals(null, queryString("claim_owner", "m-5"));
    }

    @Test
    void aParkedMessageIsListedWithItsLastErrorAndTheTimeItWasParked() {
        insert("m-9", "PENDING", 0, NOW.minusSeconds(10), null);
        insert("m-10", "PUBLISHED", 1, NOW.minusSeconds(10), null);
        store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());
        store.park("relay-a", "m-9", "EVENT_PAYLOAD_INVALID", NOW.plusSeconds(1));

        List<ParkedOutboxMessage> parked = store.listParked(10);

        assertEquals(List.of(new ParkedOutboxMessage("event-m-9", "m-9", "TenantFirstOwnerAccepted", "1.0.0",
            "platform-tenant", 100L, 1, "EVENT_PAYLOAD_INVALID", NOW.minusSeconds(60), NOW.plusSeconds(1))), parked);
    }

    @Test
    void aReplayedMessageIsDueAgainWithAFreshAttemptBudgetAndTheSameEventId() {
        insert("m-11", "PARKED", 8, NOW.minusSeconds(10), null);

        assertTrue(store.replayParked("event-m-11", NOW));

        assertEquals("PENDING", queryString("status", "m-11"));
        assertEquals("0", queryString("attempt_count", "m-11"));
        assertEquals(null, queryString("last_error_code", "m-11"));
        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());
        assertEquals(List.of("event-m-11"), claimed.stream().map(CanonicalOutboxMessage::eventId).toList());
        assertEquals(1, claimed.get(0).attemptCount());
    }

    @Test
    void onlyAParkedMessageCanBeReplayed() {
        insert("m-12", "PENDING", 2, NOW.minusSeconds(10), null);

        assertFalse(store.replayParked("event-m-12", NOW));
        assertFalse(store.replayParked("event-unknown", NOW));
        assertEquals("2", queryString("attempt_count", "m-12"));
    }

    @Test
    void aDiscardedMessageIsNeverClaimedAndOnlyAParkedOneIsDiscarded() {
        insert("m-13", "PARKED", 8, NOW.minusSeconds(10), null);
        insert("m-14", "PENDING", 0, NOW.minusSeconds(10), null, "200", NOW.minusSeconds(60));

        assertTrue(store.discardParked("event-m-13", NOW));
        assertFalse(store.discardParked("event-m-14", NOW));
        assertFalse(store.discardParked("event-unknown", NOW));

        assertEquals("DISCARDED", queryString("status", "m-13"));
        assertEquals(List.of("event-m-14"), store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10,
            Set.of()).stream()
            .map(CanonicalOutboxMessage::eventId).toList());
        assertEquals(List.of(), store.listParked(10));
    }

    @Test
    void aPublishedMessageIsRepublishedWithItsEventIdAndAFreshBudgetWithinTheRetention() {
        insert("m-15", "PUBLISHED", 1, NOW.minusDays(2), null);
        published("m-15", NOW.minusDays(1));
        insert("m-16", "PUBLISHED", 1, NOW.minusDays(20), null, "300", NOW.minusDays(20));
        published("m-16", NOW.minusDays(15));

        assertEquals(Optional.of(new OutboxMessageState("PUBLISHED", NOW.minusDays(1))),
            store.find("event-m-15"));
        assertTrue(store.republish("event-m-15", NOW, NOW.minusDays(14)));
        assertFalse(store.republish("event-m-16", NOW, NOW.minusDays(14)), "published before the retention");
        assertFalse(store.republish("event-m-15", NOW, NOW.minusDays(14)), "no longer published");

        assertEquals("PENDING", queryString("status", "m-15"));
        assertEquals("0", queryString("attempt_count", "m-15"));
        assertEquals(null, queryString("published_at", "m-15"));
        List<CanonicalOutboxMessage> claimed = store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 10, Set.of());
        assertEquals(List.of("event-m-15"), claimed.stream().map(CanonicalOutboxMessage::eventId).toList());
        assertEquals(Optional.empty(), store.find("event-unknown"));
    }

    @Test
    void aClaimTakesTheOthersWhileAnotherTransactionHoldsAMessage() throws Exception {
        // Who waits for nobody cannot deadlock. The held message's successor stays behind it: its key leaves in order.
        insert("a", "PENDING", 0, NOW.minusSeconds(3), null, "key-1", NOW.minusSeconds(30));
        insert("b", "PENDING", 0, NOW.minusSeconds(2), null, "key-1", NOW.minusSeconds(20));
        insert("c", "PENDING", 0, NOW.minusSeconds(1), null, "key-2", NOW.minusSeconds(10));

        List<String> others = whileAnotherTransaction("UPDATE " + table + " SET last_error_code = 'HELD'"
            + " WHERE message_id = 'a'", () -> claim(store, "relay-b", 10));

        assertEquals(List.of("c"), others);
        assertEquals(List.of("a", "b"), claim(store, "relay-a", 10));
    }

    @Test
    void aMessageStaysBehindTheEarlierOneThatAnotherRelayClaimedSinceTheCandidatesWereRead() {
        // Relay b has read "a" and "b" as pending when relay a claims "a", which fills its batch, and commits. Relay b must
        // not take "b": it could leave before "a".
        insert("a", "PENDING", 0, NOW.minusSeconds(3), null, "key-1", NOW.minusSeconds(30));
        insert("b", "PENDING", 0, NOW.minusSeconds(2), null, "key-1", NOW.minusSeconds(20));
        JdbcOutboxMessageStore relayB = observed(
            () -> assertEquals(List.of("a"), elsewhere(() -> claim(store, "relay-a", 1))), () -> { });

        assertEquals(List.of(), claim(relayB, "relay-b", 10));
        assertEquals("PENDING", queryString("status", "b"));
    }

    @Test
    void relaysThatReadTheSameMessagesInOppositeOrdersShareThem() throws Exception {
        // Relay a has read "a" and "b" when "a" is released for a later try, so relay b reads "b" first. Each claims one
        // and comes to the one the other has locked: if it waited, the database would end one of them as a deadlock.
        insert("a", "PENDING", 0, NOW.minusSeconds(3), null, "key-1", NOW.minusSeconds(30));
        insert("b", "PENDING", 0, NOW.minusSeconds(2), null, "key-2", NOW.minusSeconds(20));
        CountDownLatch aIsClaimed = new CountDownLatch(1);
        CountDownLatch bIsClaimed = new CountDownLatch(1);
        AtomicReference<Future<List<String>>> other = new AtomicReference<>();
        JdbcOutboxMessageStore relayB = observed(() -> { }, () -> {
            bIsClaimed.countDown();
            await(aIsClaimed);
        });
        JdbcOutboxMessageStore relayA = observed(() -> {
            elsewhere(() -> jdbcTemplate.update("UPDATE " + table + " SET available_at = ? WHERE message_id = 'a'",
                timestamp(NOW.minusSeconds(1))));
            other.set(otherRelay.submit(() -> claim(relayB, "relay-b", 10)));
            await(bIsClaimed);
        }, aIsClaimed::countDown);

        String here = outcome(() -> claim(relayA, "relay-a", 10));
        assertEquals("a claims [a], b claims [b]",
            "a claims " + here + ", b claims " + outcome(() -> other.get().get(10, TimeUnit.SECONDS)));
    }

    @Test
    void aClaimTakesTheNextMessagesWhileAnotherRelayClaimsAWholeBatch() {
        for (int i = 1; i <= 5; i++) {
            insert("m-" + i, "PENDING", 0, NOW.minusSeconds(10 - i), null, "key-" + i, NOW.minusSeconds(30 - i));
        }

        List<String> claimed = whileAnotherTransaction("UPDATE " + table + " SET last_error_code = 'HELD'"
            + " WHERE message_id IN ('m-1', 'm-2')", () -> claim(store, "relay-b", 2));

        assertEquals(List.of("m-3", "m-4"), claimed);
    }

    @Test
    void aMessageThatIsRepublishedAtThatMomentIsNotPurged() throws Exception {
        OffsetDateTime cutoff = NOW.minusDays(14);
        for (int i = 1; i <= 3; i++) {
            insert("old-" + i, "PUBLISHED", 1, NOW.minusDays(20), null, "key-" + i, NOW.minusDays(20));
            published("old-" + i, cutoff.minusSeconds(i));
        }

        int purged = whileAnotherTransaction("UPDATE " + table + " SET status = 'PENDING' WHERE message_id = 'old-1'",
            () -> store.purge(cutoff, 10));

        assertEquals(2, purged);
        assertEquals(List.of("old-1"), claim(store, "relay-a", 10));
    }

    @Test
    void publishedAndDiscardedMessagesOlderThanTheCutoffArePurgedABatchAtATime() {
        OffsetDateTime cutoff = NOW.minusDays(14);
        for (int i = 1; i <= 3; i++) {
            insert("old-" + i, "PUBLISHED", 1, NOW.minusDays(20), null, "key-" + i, NOW.minusDays(20));
            published("old-" + i, cutoff.minusSeconds(i));
        }
        insert("recent", "PUBLISHED", 1, NOW.minusDays(1), null, "key-4", NOW.minusDays(1));
        published("recent", cutoff.plusSeconds(1));
        insert("discarded", "PARKED", 8, NOW.minusDays(20), null, "key-5", NOW.minusDays(20));
        store.discardParked("event-discarded", cutoff.minusDays(1));
        insert("parked", "PARKED", 8, NOW.minusDays(20), null, "key-6", NOW.minusDays(20));
        insert("pending", "PENDING", 0, NOW.minusDays(20), null, "key-7", NOW.minusDays(20));

        assertEquals(2, store.purge(cutoff, 2));
        assertEquals(2, store.purge(cutoff, 2));
        assertEquals(0, store.purge(cutoff, 2));

        assertEquals(List.of("parked", "pending", "recent"), jdbcTemplate.queryForList(
            "SELECT message_id FROM " + table + " ORDER BY message_id", String.class));
    }

    @Test
    void aPurgeKeepsItsLimitWhereTheDatabaseTakesTheOutboxForSmall() {
        // PostgreSQL joins such a table row by row and would choose the batch anew for each of them.
        OffsetDateTime cutoff = NOW.minusDays(14);
        for (int i = 1; i <= 5; i++) {
            insert("old-" + i, "PUBLISHED", 1, NOW.minusDays(20), null, "key-" + i, NOW.minusDays(20));
            published("old-" + i, cutoff.minusSeconds(i));
            if (i == 1) {
                jdbcTemplate.execute((System.getenv("BRIX_P0_POSTGRES_URL") == null ? "ANALYZE TABLE " : "ANALYZE ") + table);
            }
        }

        assertEquals(2, store.purge(cutoff, 2));
        assertEquals(3, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class));
    }

    @Test
    void messagesAreListedByTheirNumbersTheLastWrittenFirst() {
        // Message page design §2, root HOST-025. Of two transactions that write at the same moment, the one that gets the
        // later number may have the earlier time.
        insert("a", "PENDING", 0, NOW, null, "key-1", NOW.minusSeconds(30));
        insert("b", "PENDING", 0, NOW, null, "key-2", NOW.minusSeconds(10));
        insert("c", "PENDING", 0, NOW, null, "key-3", NOW.minusSeconds(20));

        List<StoredOutboxMessage> all = store.latest(new OutboxSearch(null, null, null, null, null), 10);

        assertEquals(List.of("event-c", "event-b", "event-a"), ids(all));
        assertEquals(List.of("event-c", "event-b"), ids(store.latest(new OutboxSearch(null, null, null, null, null), 2)));
        assertEquals(List.of("event-a"),
            ids(store.latest(new OutboxSearch(null, null, null, null, all.get(1).seq()), 10)), "below a number, without it");
        assertThrows(IllegalArgumentException.class,
            () -> store.latest(new OutboxSearch(null, null, null, null, null), 0));
        assertEquals("platform-tenant", store.ownerId());
    }

    @Test
    void messagesAreFoundByTypeStatusNumberAndTime() {
        insertTyped("a", "Placed", "key-1", NOW.minusSeconds(40));
        insert("b", "IN_FLIGHT", 1, NOW, NOW.plusSeconds(30), "key-2", NOW.minusSeconds(30));
        insert("c", "PARKED", 5, NOW, null, "key-3", NOW.minusSeconds(20));
        insert("d", "DISCARDED", 5, NOW, null, "key-4", NOW.minusSeconds(10));
        jdbcTemplate.update("UPDATE " + table + " SET created_at = occurred_at");

        assertEquals(List.of("event-a"), ids(found("Placed", Set.of(), null, null)));
        assertEquals(List.of("event-b", "event-a"), ids(found(null, Set.of("PENDING", "IN_FLIGHT"), null, null)));
        assertEquals(List.of("event-d"), ids(found(null, Set.of("DISCARDED"), null, null)));
        assertEquals(List.of(), ids(found(null, Set.of("PUBLISHED"), null, null)));
        assertEquals(List.of("event-c"), ids(found(null, Set.of(), "event-c", null)));
        assertEquals(List.of("event-b", "event-a"), ids(found(null, Set.of(), null, NOW.minusSeconds(20))),
            "before a time, without it");
        assertEquals(List.of(), ids(found("Placed", Set.of("PARKED"), null, null)));
        assertEquals(List.of(), ids(found("Placed' OR '1'='1", Set.of("PENDING' OR '1'='1"), "x' OR '1'='1", null)));
    }

    @Test
    void aListedMessageSaysWhatBecameOfItAndHoldsNoPayload() {
        insert("a", "PENDING", 0, NOW.minusSeconds(5), null, "a-business-number", NOW.minusSeconds(30));
        store.claimDue("relay-a", NOW, Duration.ofSeconds(30), 1, Set.of());
        store.markPublished("relay-a", "a", NOW.plusSeconds(1));
        jdbcTemplate.update("UPDATE " + table + " SET payload = ?, traceparent = ?, tenant_id = ? WHERE message_id = 'a'",
            "{\"name\": \"a secret\"}", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01", 9_223_372_036_854_775_807L);

        StoredOutboxMessage listed = store.latest(OutboxSearch.forId("event-a"), 1).get(0);

        assertEquals(new StoredOutboxMessage(listed.seq(), "event-a", "EVENT", "TenantFirstOwnerAccepted", "1.0.0",
            "platform-tenant", 9_223_372_036_854_775_807L, "PUBLISHED", NOW.minusSeconds(60), NOW.plusSeconds(1),
            NOW.minusSeconds(5), 1, null, "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"), listed);
        assertFalse(listed.toString().contains("a-business-number"), listed.toString());
        assertEquals(Optional.of("{\"name\": \"a secret\"}"), store.payload("event-a"));
        assertEquals(Optional.empty(), store.payload("a"), "a payload goes by the event id");
    }

    @Test
    void backlogSnapshotReportsPendingInFlightParkedAndOldestAge() {
        insert("m-6", "PENDING", 0, NOW.minusSeconds(60), null);
        insert("m-7", "IN_FLIGHT", 1, NOW.minusSeconds(20), NOW.plusSeconds(30));
        insert("m-8", "PARKED", 3, NOW.minusSeconds(10), null);

        OutboxBacklogSnapshot snapshot = store.readBacklog(NOW);

        assertEquals(1, snapshot.pendingCount());
        assertEquals(1, snapshot.inFlightCount());
        assertEquals(1, snapshot.parkedCount());
        assertEquals(Duration.ofSeconds(60), snapshot.oldestPendingAge());
        assertEquals(Duration.ofSeconds(60), snapshot.oldestWaitingAge());
    }

    @Test
    void theOldestThatWaitsMayBeOnItsWay() {
        OffsetDateTime written = NOW.minusSeconds(90);
        insert("m-1", "IN_FLIGHT", 1, NOW.minusSeconds(20), NOW.plusSeconds(30));
        jdbcTemplate.update("UPDATE " + table + " SET created_at = ? WHERE message_id = 'm-1'", timestamp(written));
        assertEquals(Duration.ZERO, store.readBacklog(NOW).oldestPendingAge(), "none is pending");
        assertEquals(Duration.ofSeconds(90), store.readBacklog(NOW).oldestWaitingAge());

        insert("m-2", "PENDING", 0, NOW.minusSeconds(5), null);
        jdbcTemplate.update("UPDATE " + table + " SET created_at = ? WHERE message_id = 'm-2'",
            timestamp(written.minusSeconds(30)));
        assertEquals(Duration.ofSeconds(120), store.readBacklog(NOW).oldestWaitingAge());
    }

    private List<String> claimedAt(OffsetDateTime now) {
        return store.claimDue("relay-a", now, Duration.ofSeconds(30), 10, Set.of()).stream()
            .map(CanonicalOutboxMessage::messageId)
            .toList();
    }

    private static List<String> claim(JdbcOutboxMessageStore outbox, String relay, int batch) {
        return outbox.claimDue(relay, NOW, Duration.ofSeconds(30), batch, Set.of()).stream()
            .map(CanonicalOutboxMessage::messageId)
            .toList();
    }

    /** What a relay claimed, or why it failed: either of two relays may be the one the database ends. */
    private static String outcome(Callable<List<String>> claim) {
        try {
            return claim.call().toString();
        } catch (Exception failure) {
            return failure.toString();
        }
    }

    /** A relay's store that does something once it has read its candidates, and once it has claimed the first of them. */
    private JdbcOutboxMessageStore observed(Runnable hasRead, Runnable hasClaimedOne) {
        AtomicBoolean claimedOne = new AtomicBoolean();
        JdbcTemplate statements = new JdbcTemplate(jdbcTemplate.getDataSource()) {
            @Override
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... arguments) {
                List<T> rows = super.query(sql, rowMapper, arguments);
                if (!claimedOne.get()) {
                    hasRead.run();
                }
                return rows;
            }

            @Override
            public int update(String sql, Object... arguments) {
                int rows = super.update(sql, arguments);
                if (claimedOne.compareAndSet(false, true)) {
                    hasClaimedOne.run();
                }
                return rows;
            }
        };
        return new JdbcOutboxMessageStore(statements, transactions, table, "platform-tenant");
    }

    /** Runs {@code work} on another thread while a transaction that has run {@code statement} is open, then commits it. */
    private <T> T whileAnotherTransaction(String statement, Callable<T> work) {
        return transactions.execute(status -> {
            assertTrue(jdbcTemplate.update(statement) > 0);
            return elsewhere(work);
        });
    }

    /** What another relay or clean-up does meanwhile. It must not wait for this thread's transaction. */
    private <T> T elsewhere(Callable<T> work) {
        try {
            return otherRelay.submit(work).get(10, TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new AssertionError("it waited for the other transaction, or failed", failure);
        }
    }

    private static void await(CountDownLatch other) {
        try {
            assertTrue(other.await(10, TimeUnit.SECONDS), "the other relay did not come this far");
        } catch (InterruptedException interrupted) {
            throw new AssertionError(interrupted);
        }
    }

    private List<StoredOutboxMessage> found(String type, Set<String> statuses, String eventId, OffsetDateTime before) {
        return store.latest(new OutboxSearch(type, statuses, eventId, before, null), 10);
    }

    private static List<String> ids(List<StoredOutboxMessage> messages) {
        return messages.stream().map(StoredOutboxMessage::eventId).toList();
    }

    private void insert(
            String id,
            String status,
            int attemptCount,
            OffsetDateTime availableAt,
            OffsetDateTime claimUntil) {
        insert(id, status, attemptCount, availableAt, claimUntil, "100", NOW.minusSeconds(60));
    }

    private void insert(
            String id,
            String status,
            int attemptCount,
            OffsetDateTime availableAt,
            OffsetDateTime claimUntil,
            String partitionKey,
            OffsetDateTime occurredAt) {
        insert(id, status, attemptCount, availableAt, claimUntil, partitionKey, occurredAt, "TenantFirstOwnerAccepted");
    }

    private void insertTyped(String id, String type, String partitionKey, OffsetDateTime occurredAt) {
        insert(id, "PENDING", 0, NOW.minusSeconds(1), null, partitionKey, occurredAt, type);
    }

    private void insert(
            String id,
            String status,
            int attemptCount,
            OffsetDateTime availableAt,
            OffsetDateTime claimUntil,
            String partitionKey,
            OffsetDateTime occurredAt,
            String type) {
        jdbcTemplate.update("""
            INSERT INTO %s (
                message_id, event_id, message_kind, message_type, event_type, schema_version,
                reliability, producer_plugin_id, scope, tenant_id, partition_key,
                occurred_at, correlation_id, payload, status, available_at,
                attempt_count, claim_until, created_at
            ) VALUES (?, ?, 'EVENT', ?, ?, '1.0.0',
                'CRITICAL', 'platform-tenant', 'TENANT', 100, ?,
                ?, ?, ?, ?, ?, ?, ?, ?)
            """.formatted(table),
            id,
            "event-" + id,
            type,
            type,
            partitionKey,
            timestamp(occurredAt),
            "corr-" + id,
            "{\"tenantId\":100}",
            status,
            timestamp(availableAt),
            attemptCount,
            claimUntil == null ? null : timestamp(claimUntil),
            timestamp(NOW.minusSeconds(60)));
    }

    private void published(String messageId, OffsetDateTime publishedAt) {
        jdbcTemplate.update("UPDATE " + table + " SET published_at = ? WHERE message_id = ?", timestamp(publishedAt),
            messageId);
    }

    private String queryString(String column, String messageId) {
        return jdbcTemplate.query(
            "SELECT " + column + " FROM " + table + " WHERE message_id = ?",
            rs -> rs.next() ? rs.getString(1) : null,
            messageId);
    }

    private static java.sql.Timestamp timestamp(OffsetDateTime value) {
        return java.sql.Timestamp.from(value.toInstant().atZone(ZoneOffset.UTC).toInstant());
    }
}
