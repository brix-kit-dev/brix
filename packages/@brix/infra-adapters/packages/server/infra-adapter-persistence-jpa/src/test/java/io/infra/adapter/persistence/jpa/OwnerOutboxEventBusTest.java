/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.postgresql.ds.PGSimpleDataSource;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.model.PluginManifest;
import io.runtime.orchestrator.event.BestEffortEventSender;
import io.runtime.orchestrator.event.MessagePayloads;
import io.runtime.orchestrator.event.PayloadLimit;
import io.runtime.orchestrator.event.conformance.ConformanceWorld;
import io.runtime.orchestrator.event.conformance.PayloadVectors;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.sdk.capability.EventPublishException;
import io.runtime.sdk.capability.EventPublishException.Code;
import io.runtime.sdk.event.DomainEvent;
import io.runtime.sdk.event.EventScope;
import io.runtime.sdk.event.IntegrationEvent;

/**
 * The owner outbox bus writes declared CRITICAL/STANDARD events in the owner's own transaction and refuses
 * everything else (root BRX-RS-MESSAGE-021, MESSAGE-022, DATA-008; P4 design D13). H2 by default; the
 * reference DCP (PostgreSQL, JSONB payload) when {@code BRIX_P0_POSTGRES_URL}, {@code BRIX_P0_POSTGRES_USER}
 * and {@code BRIX_P0_POSTGRES_PASSWORD} point at a throwaway database.
 */
class OwnerOutboxEventBusTest {

    private static final String OWNER = "test-owner";
    /** The class path that holds the test owner's payload schemas. */
    private static final ClassLoader SCHEMAS = OwnerOutboxEventBusTest.class.getClassLoader();
    private static final Instant NOW = Instant.parse("2026-10-29T01:00:00Z");

    private final String outbox = "owner_outbox_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private final ObjectMapper json = new ObjectMapper();
    private DataSource dataSource;
    private boolean postgres;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private OwnerOutboxEventBus bus;

    /** A tenant fact whose manifest id comes from the class name. */
    static final class MemberAcceptedEvent extends IntegrationEvent {
        MemberAcceptedEvent(String tenantId) {
            super(OWNER, tenantId);
        }

        @Override
        public String getRoutingKey() {
            return "member-7";
        }

        @Override
        public Object payload() {
            return Map.of("memberId", 7, "role", "OWNER");
        }
    }

    /** The same declared type with no tenant, so a PLATFORM fact. */
    static final class PlatformMemberAcceptedEvent extends IntegrationEvent {
        PlatformMemberAcceptedEvent() {
            super(OWNER);
        }

        @Override
        public String eventTypeId() {
            return "MemberAccepted";
        }

        @Override
        public String getRoutingKey() {
            return "member-8";
        }

        @Override
        public Object payload() {
            return Map.of("memberId", 8);
        }
    }

    static final class HeartbeatEvent extends IntegrationEvent {
        HeartbeatEvent() {
            super(OWNER);
        }

        @Override
        public String getRoutingKey() {
            return "heartbeat";
        }

        @Override
        public Object payload() {
            return Map.of();
        }
    }

    static final class UndeclaredEvent extends IntegrationEvent {
        UndeclaredEvent() {
            super(OWNER);
        }

        @Override
        public String getRoutingKey() {
            return "undeclared";
        }

        @Override
        public Object payload() {
            return Map.of();
        }
    }

    /** The declared MemberAccepted with the scope it says it has, whatever its tenant. */
    static final class ScopedMemberAcceptedEvent extends IntegrationEvent {
        private final EventScope scope;

        ScopedMemberAcceptedEvent(String tenantId, EventScope scope) {
            super(OWNER, tenantId);
            this.scope = scope;
        }

        @Override
        public String eventTypeId() {
            return "MemberAccepted";
        }

        @Override
        public EventScope scope() {
            return scope;
        }

        @Override
        public String getRoutingKey() {
            return "member-9";
        }

        @Override
        public Object payload() {
            return Map.of("memberId", 9);
        }
    }

    /** The declared MemberAccepted or BEST_EFFORT Heartbeat with the partition key and the time it says it has. */
    static final class EnvelopedEvent extends IntegrationEvent {
        private final String type;
        private final String routingKey;
        private final boolean timed;

        EnvelopedEvent(String type, String tenantId, String routingKey, boolean timed) {
            super(OWNER, tenantId);
            this.type = type;
            this.routingKey = routingKey;
            this.timed = timed;
        }

        @Override
        public String eventTypeId() {
            return type;
        }

        @Override
        public String getRoutingKey() {
            return routingKey;
        }

        @Override
        public Instant getTimestamp() {
            return timed ? super.getTimestamp() : null;
        }

        @Override
        public Object payload() {
            return "MemberAccepted".equals(type) ? Map.of("memberId", 10) : Map.of();
        }
    }

    /** The declared BEST_EFFORT Heartbeat, of one tenant. */
    static final class TenantHeartbeatEvent extends IntegrationEvent {
        TenantHeartbeatEvent() {
            super(OWNER, "910001");
        }

        @Override
        public String eventTypeId() {
            return "Heartbeat";
        }

        @Override
        public String getRoutingKey() {
            return "heartbeat";
        }

        @Override
        public Object payload() {
            return Map.of();
        }
    }

    /** The declared BEST_EFFORT Heartbeat, saying it is of no scope. */
    static final class ScopelessHeartbeatEvent extends IntegrationEvent {
        ScopelessHeartbeatEvent() {
            super(OWNER);
        }

        @Override
        public String eventTypeId() {
            return "Heartbeat";
        }

        @Override
        public EventScope scope() {
            return null;
        }

        @Override
        public String getRoutingKey() {
            return "heartbeat";
        }

        @Override
        public Object payload() {
            return Map.of();
        }
    }

    /**
     * A member and numbers: {@code {"memberId":7,"scores":[...]}} takes 26 bytes around them.
     *
     * @param memberId the member
     * @param scores the numbers
     */
    record Scores(int memberId, List<Double> scores) {
    }

    /** A payload whose member cannot be read, as a getter that fails. */
    record Unwritable(String value) {
        @Override
        public String value() {
            throw new IllegalStateException("the member cannot be read");
        }
    }

    @BeforeEach
    void setUp() {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        postgres = url != null && !url.isBlank();
        if (postgres) {
            PGSimpleDataSource pg = new PGSimpleDataSource();
            pg.setUrl(url);
            pg.setUser(System.getenv("BRIX_P0_POSTGRES_USER"));
            pg.setPassword(System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
            dataSource = pg;
        } else {
            JdbcDataSource h2 = new JdbcDataSource();
            h2.setURL("jdbc:h2:mem:outbox-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
            dataSource = h2;
        }
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE " + outbox + " ("
            + "message_id VARCHAR(64) PRIMARY KEY, event_id VARCHAR(64) NOT NULL, message_kind VARCHAR(20) NOT NULL,"
            + " message_type VARCHAR(128) NOT NULL, event_type VARCHAR(128) NOT NULL, schema_version VARCHAR(16) NOT NULL,"
            + " tenant_id BIGINT, partition_key VARCHAR(128) NOT NULL, payload "
            + (postgres ? "JSONB" : "VARCHAR(1048576)")
            + " NOT NULL, reliability VARCHAR(20) NOT NULL, producer_plugin_id VARCHAR(128) NOT NULL,"
            + " scope VARCHAR(20) NOT NULL, correlation_id VARCHAR(128) NOT NULL, causation_id VARCHAR(128),"
            + " traceparent VARCHAR(128), tracestate VARCHAR(512), status VARCHAR(20) NOT NULL,"
            + " occurred_at TIMESTAMP WITH TIME ZONE NOT NULL, available_at TIMESTAMP WITH TIME ZONE NOT NULL,"
            + " attempt_count INTEGER NOT NULL, claim_owner VARCHAR(128), claim_until TIMESTAMP WITH TIME ZONE,"
            + " published_at TIMESTAMP WITH TIME ZONE, last_error_code VARCHAR(128),"
            + " created_at TIMESTAMP WITH TIME ZONE NOT NULL)");
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        List<PluginManifest.EventPublish> publications = new PluginManifestLoader()
            .loadActiveFromClasspath(OwnerOutboxEventBusTest.class).getEvents().getPublishes();
        bus = new OwnerOutboxEventBus(OWNER, outbox, publications, SCHEMAS, dataSource,
            Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void dropOutbox() {
        jdbc.execute("DROP TABLE " + outbox);
    }

    @Test
    void aDeclaredEventIsWrittenWithTheOwnersTransaction() {
        MemberAcceptedEvent event = new MemberAcceptedEvent("910001");

        inUnitOfWork(OWNER, false, TenantScope.tenant(910001L), status -> bus.publishIntegration(event));

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM " + outbox);
        assertEquals(event.getEventId(), row.get("message_id"));
        assertEquals(event.getEventId(), row.get("event_id"));
        assertEquals("EVENT", row.get("message_kind"));
        assertEquals("MemberAccepted", row.get("message_type"));
        assertEquals("MemberAccepted", row.get("event_type"));
        assertEquals("1.2.0", row.get("schema_version"), "the version the manifest declares");
        assertEquals("CRITICAL", row.get("reliability"));
        assertEquals(OWNER, row.get("producer_plugin_id"));
        assertEquals("TENANT", row.get("scope"));
        assertEquals(910001L, ((Number) row.get("tenant_id")).longValue());
        assertEquals("member-7", row.get("partition_key"));
        assertEquals(event.getEventId(), row.get("correlation_id"), "the event id when nothing else correlates it");
        assertTrue(((String) row.get("traceparent")).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-01"));
        assertEquals("PENDING", row.get("status"));
        assertEquals(0, ((Number) row.get("attempt_count")).intValue());
        assertEquals(Map.of("memberId", 7, "role", "OWNER"), json.readValue(String.valueOf(row.get("payload")), Map.class));
    }

    @Test
    void aPlatformEventCarriesNoTenant() {
        PlatformMemberAcceptedEvent event = new PlatformMemberAcceptedEvent();

        inUnitOfWork(OWNER, false, TenantScope.none(), status -> bus.publishIntegration(event));

        Map<String, Object> row = jdbc.queryForMap("SELECT scope, tenant_id, partition_key FROM " + outbox);
        assertEquals(EventScope.PLATFORM.name(), row.get("scope"));
        assertNull(row.get("tenant_id"));
        assertEquals("member-8", row.get("partition_key"));
    }

    @Test
    void aRolledBackTransactionLeavesNoEvent() {
        inUnitOfWork(OWNER, false, TenantScope.tenant(910001L), status -> {
            bus.publishIntegration(new MemberAcceptedEvent("910001"));
            status.setRollbackOnly();
        });

        assertEquals(0, rows());
    }

    @Test
    void outsideTheOwnersUnitOfWorkNothingIsWritten() {
        MemberAcceptedEvent event = new MemberAcceptedEvent("910001");

        assertRefused(Code.NO_ACTIVE_TRANSACTION, event, "no_unit_of_work", () -> bus.publishIntegration(event),
            "no transaction");
        assertRefused(Code.NO_ACTIVE_TRANSACTION, event, "no_unit_of_work", () -> transactions.executeWithoutResult(
            status -> bus.publishIntegration(event)), "a transaction no owner opened");
        assertRefused(Code.NO_ACTIVE_TRANSACTION, event, "no_unit_of_work", () -> inUnitOfWork("other-owner", false,
            TenantScope.tenant(910001L), status -> bus.publishIntegration(event)), "another owner's unit of work");
        assertRefused(Code.NO_ACTIVE_TRANSACTION, event, "read_only", () -> inUnitOfWork(OWNER, true,
            TenantScope.tenant(910001L), status -> bus.publishIntegration(event)), "a read-only unit of work");
        assertEquals(0, rows());
    }

    @Test
    void onlyDeclaredEventsArePublished() {
        UndeclaredEvent undeclared = new UndeclaredEvent();
        assertRefused(Code.UNDECLARED_EVENT, undeclared, "not_declared", () -> inUnitOfWork(OWNER, false,
            TenantScope.none(), status -> bus.publishIntegration(undeclared)), "not under events.publishes");

        DomainEvent domain = new DomainEvent() {
            @Override
            public String getAggregateId() {
                return "member-7";
            }

            @Override
            public String getAggregateType() {
                return "member";
            }
        };
        Refusal refusal = refusal(() -> inUnitOfWork(OWNER, false, TenantScope.none(), status -> bus.publish(domain)),
            "a domain event");
        assertSame(Code.INVALID_EVENT, refusal.exception().errorCode());
        assertEquals(Map.of(), refusal.exception().safeParameters(), "a domain event declares no type");
        assertEquals(List.of(warning(Code.INVALID_EVENT, domain.getEventType(), domain.getEventId(), "domain_event")),
            refusal.warnings(), "the log names its class");
        assertEquals(0, rows());
    }

    @Test
    void aReliabilityTheBusDoesNotKnowIsRefused() {
        // "critical" too: the bus reads the manifest's value as written, which the manifest's check takes in capitals
        // only (convergence list point 45n-1, review item M5).
        for (String reliability : List.of("SOMETIMES", "critical")) {
            PluginManifest.EventPublish declared = new PluginManifest.EventPublish();
            declared.setEventType("MemberAccepted");
            declared.setVersion("1.2.0");
            declared.setReliability(reliability);
            declared.setSchemaRef("brix://schemas/test-owner/member-accepted/1.2.0");
            OwnerOutboxEventBus unknown = new OwnerOutboxEventBus(OWNER, outbox, List.of(declared), SCHEMAS,
                dataSource, Clock.fixed(NOW, ZoneOffset.UTC));
            MemberAcceptedEvent event = new MemberAcceptedEvent("910001");

            assertRefused(Code.UNDECLARED_EVENT, event, "reliability_invalid", () -> inUnitOfWork(OWNER, false,
                TenantScope.tenant(910001L), status -> unknown.publishIntegration(event)), reliability);
        }
        assertEquals(0, rows());
    }

    @Test
    void anEventWithoutItsPartitionKeyOrItsTimeIsRefusedBeforeAnythingIsWrittenOrSent() {
        // Convergence list point 45n-1 (review item M5): the bus wrote the event id as the partition key of an event
        // that named none, and the time it sent a BEST_EFFORT event that named no time of its own; the envelope
        // carries the event's own (root BRX-RS-MESSAGE-021).
        List<CanonicalOutboxMessage> sent = new ArrayList<>();
        OwnerOutboxEventBus bestEffortBus = busSendingTo(sent::add);
        for (String key : Arrays.asList(null, "", " ")) {
            EnvelopedEvent critical = new EnvelopedEvent("MemberAccepted", "910001", key, true);
            assertRefused(Code.INVALID_EVENT, critical, "partition_key_missing", () -> inUnitOfWork(OWNER, false,
                TenantScope.tenant(910001L), status -> bus.publishIntegration(critical)), "CRITICAL keyed " + key);
            EnvelopedEvent bestEffort = new EnvelopedEvent("Heartbeat", null, key, true);
            assertRefused(Code.INVALID_EVENT, bestEffort, "partition_key_missing",
                () -> bestEffortBus.publishIntegration(bestEffort), "BEST_EFFORT keyed " + key);
        }
        EnvelopedEvent untimed = new EnvelopedEvent("MemberAccepted", "910001", "member-10", false);
        assertRefused(Code.INVALID_EVENT, untimed, "occurred_at_missing", () -> inUnitOfWork(OWNER, false,
            TenantScope.tenant(910001L), status -> bus.publishIntegration(untimed)), "CRITICAL without its time");
        EnvelopedEvent untimedBestEffort = new EnvelopedEvent("Heartbeat", null, "heartbeat", false);
        assertRefused(Code.INVALID_EVENT, untimedBestEffort, "occurred_at_missing",
            () -> bestEffortBus.publishIntegration(untimedBestEffort), "BEST_EFFORT without its time");
        assertEquals(0, rows());
        assertEquals(List.of(), sent);

        EnvelopedEvent named = new EnvelopedEvent("MemberAccepted", "910001", "member-10", true);
        inUnitOfWork(OWNER, false, TenantScope.tenant(910001L), status -> bus.publishIntegration(named));
        assertEquals("member-10", jdbc.queryForObject("SELECT partition_key FROM " + outbox, String.class));
        bestEffortBus.publishIntegration(new EnvelopedEvent("Heartbeat", null, "heartbeat", true));
        assertEquals("heartbeat", sent.get(0).partitionKey());
    }

    @Test
    void anEventIsTenantWithANumericTenantOrPlatformWithoutOne() {
        ScopedMemberAcceptedEvent platformWithTenant = new ScopedMemberAcceptedEvent("910001", EventScope.PLATFORM);
        assertRefused(Code.INVALID_EVENT, platformWithTenant, "platform_with_tenant", () -> inUnitOfWork(OWNER, false,
            TenantScope.tenant(910001L), status -> bus.publishIntegration(platformWithTenant)), "a PLATFORM event");
        ScopedMemberAcceptedEvent noScope = new ScopedMemberAcceptedEvent("910001", null);
        assertRefused(Code.INVALID_EVENT, noScope, "scope_invalid", () -> inUnitOfWork(OWNER, false,
            TenantScope.tenant(910001L), status -> bus.publishIntegration(noScope)), "neither TENANT nor PLATFORM");
        MemberAcceptedEvent notATenant = new MemberAcceptedEvent("default");
        // The line says which check refused the event, never the value it refused.
        assertRefused(Code.INVALID_EVENT, notATenant, "tenant_not_numeric", () -> inUnitOfWork(OWNER, false,
            TenantScope.tenant(910001L), status -> bus.publishIntegration(notATenant)), "a tenant that is no number");
        assertEquals(0, rows());
    }

    @Test
    void aBestEffortEventIsTenantOrPlatformAndATenantOneNeedsAUnitOfWork() {
        List<CanonicalOutboxMessage> sent = new ArrayList<>();
        OwnerOutboxEventBus bestEffortBus = busSendingTo(sent::add);

        TenantHeartbeatEvent tenantHeartbeat = new TenantHeartbeatEvent();
        assertRefused(Code.NO_ACTIVE_TRANSACTION, tenantHeartbeat, "no_unit_of_work",
            () -> bestEffortBus.publishIntegration(tenantHeartbeat), "a TENANT event outside a unit of work");
        ScopelessHeartbeatEvent noScope = new ScopelessHeartbeatEvent();
        assertRefused(Code.INVALID_EVENT, noScope, "scope_invalid", () -> bestEffortBus.publishIntegration(noScope),
            "neither TENANT nor PLATFORM");
        assertEquals(List.of(), sent);
    }

    @Test
    void aBestEffortEventLeavesAfterTheTransactionCommitsWithTheProducerTheRuntimeBinds() {
        // Kafka design §14 K21: no outbox row; the runtime's producer, not what the event says about itself.
        List<CanonicalOutboxMessage> sent = new ArrayList<>();
        OwnerOutboxEventBus bestEffortBus = busSendingTo(sent::add);

        inUnitOfWork(OWNER, true, TenantScope.none(), status -> {
            bestEffortBus.publishIntegration(new HeartbeatEvent());
            assertEquals(List.of(), sent, "not before the commit");
        });

        assertEquals(1, sent.size());
        CanonicalOutboxMessage message = sent.get(0);
        assertEquals("Heartbeat", message.messageType());
        assertEquals("BEST_EFFORT", message.reliability());
        assertEquals(OWNER, message.producerPluginId());
        assertEquals("PLATFORM", message.scope());
        assertEquals(0, rows());
    }

    @Test
    void aBestEffortEventOfARolledBackTransactionNeverLeaves() {
        List<CanonicalOutboxMessage> sent = new ArrayList<>();
        OwnerOutboxEventBus bestEffortBus = busSendingTo(sent::add);

        inUnitOfWork(OWNER, false, TenantScope.none(), status -> {
            bestEffortBus.publishIntegration(new HeartbeatEvent());
            status.setRollbackOnly();
        });

        assertEquals(List.of(), sent);
    }

    @Test
    void aPlatformBestEffortEventOutsideAUnitOfWorkLeavesAtOnce() {
        List<CanonicalOutboxMessage> sent = new ArrayList<>();

        busSendingTo(sent::add).publishIntegration(new HeartbeatEvent());

        assertEquals(1, sent.size());
    }

    @Test
    void anOwnerWithoutAnOutboxPublishesOnlyBestEffortEvents() {
        List<PluginManifest.EventPublish> publications = new PluginManifestLoader()
            .loadActiveFromClasspath(OwnerOutboxEventBusTest.class).getEvents().getPublishes();
        OwnerOutboxEventBus withoutOutbox = new OwnerOutboxEventBus(OWNER, null, publications, SCHEMAS, dataSource,
            Clock.fixed(NOW, ZoneOffset.UTC), () -> message -> { });

        MemberAcceptedEvent critical = new MemberAcceptedEvent("910001");
        assertRefused(Code.UNDECLARED_EVENT, critical, "no_outbox", () -> inUnitOfWork(OWNER, false,
            TenantScope.tenant(910001L), status -> withoutOutbox.publishIntegration(critical)), "a CRITICAL event");
        assertEquals(0, rows());
    }

    private OwnerOutboxEventBus busSendingTo(BestEffortEventSender sender) {
        List<PluginManifest.EventPublish> publications = new PluginManifestLoader()
            .loadActiveFromClasspath(OwnerOutboxEventBusTest.class).getEvents().getPublishes();
        return new OwnerOutboxEventBus(OWNER, outbox, publications, SCHEMAS, dataSource,
            Clock.fixed(NOW, ZoneOffset.UTC), () -> sender);
    }

    @Test
    void aTenantEventNamesOnlyATenantTheTransactionReaches() {
        MemberAcceptedEvent another = new MemberAcceptedEvent("910002");
        assertRefused(Code.TENANT_UNREACHED, another, "tenant_unreached", () -> inUnitOfWork(OWNER, false,
            TenantScope.tenant(910001L), status -> bus.publishIntegration(another)), "another tenant");
        MemberAcceptedEvent none = new MemberAcceptedEvent("910001");
        assertRefused(Code.TENANT_UNREACHED, none, "tenant_unreached", () -> inUnitOfWork(OWNER, false,
            TenantScope.none(), status -> bus.publishIntegration(none)), "a transaction that reaches no tenant");
        assertEquals(0, rows());
    }

    @Test
    void anEventWithoutAPayloadIsRefused() {
        IntegrationEvent bare = new IntegrationEvent(OWNER) {
            @Override
            public String eventTypeId() {
                return "MemberAccepted";
            }

            @Override
            public String getRoutingKey() {
                return "bare";
            }
        };

        EventPublishException refused = assertRefused(Code.PAYLOAD_INVALID, bare, "payload_missing",
            () -> inUnitOfWork(OWNER, false, TenantScope.none(), status -> bus.publishIntegration(bare)), "no payload");
        assertInstanceOf(UnsupportedOperationException.class, refused.getCause());
        assertEquals(0, rows());
    }

    @Test
    void aPayloadThatDoesNotWriteIsRefused() {
        IntegrationEvent unwritable = new IntegrationEvent(OWNER) {
            @Override
            public String eventTypeId() {
                return "MemberAccepted";
            }

            @Override
            public String getRoutingKey() {
                return "unwritable";
            }

            @Override
            public Object payload() {
                return new Unwritable("x");
            }
        };

        EventPublishException refused = assertRefused(Code.PAYLOAD_INVALID, unwritable, "payload_unwritable",
            () -> inUnitOfWork(OWNER, false, TenantScope.none(), status -> bus.publishIntegration(unwritable)),
            "a member that cannot be read");
        assertInstanceOf(JacksonException.class, refused.getCause(), "kept for the log only");
        assertEquals(0, rows());
    }

    @Test
    void aPayloadThatBreaksItsSchemaIsRefusedBeforeTheOutboxAndTheLogNamesTheRuleNotTheValue() {
        // Standard-link plan D239, D240; RFC-019 draft MESSAGE-033 items 1, 3 and 4.
        IntegrationEvent longRole = memberAccepted(Map.of("memberId", 7, "role", "SECRET-ROLE"));
        Refusal refusal = refusal(() -> inUnitOfWork(OWNER, false, TenantScope.tenant(910001L),
            status -> bus.publishIntegration(longRole)), "a role longer than its schema allows");

        assertSame(Code.PAYLOAD_INVALID, refusal.exception().errorCode());
        assertEquals(Map.of("eventType", "MemberAccepted"), refusal.exception().safeParameters());
        assertNull(refusal.exception().getCause(), "the violations are in the log, not in the exception");
        assertEquals(List.of(warning(Code.PAYLOAD_INVALID, "MemberAccepted", longRole.getEventId(), "schema_violation")
            + " violations=[/role maxLength]"), refusal.warnings());
        assertEquals(0, rows());

        // Before the outbox, not after: a plugin that catches the refusal and commits leaves no row behind.
        inUnitOfWork(OWNER, false, TenantScope.tenant(910001L), status -> refusal(
            () -> bus.publishIntegration(longRole), "caught by the plugin, whose unit of work then commits"));
        assertEquals(0, rows(), "nothing was written before the check");

        IntegrationEvent noMember = memberAccepted(Map.of("member", "SECRET-NAME"));
        Refusal missing = refusal(() -> inUnitOfWork(OWNER, false, TenantScope.tenant(910001L),
            status -> bus.publishIntegration(noMember)), "a required member left out and an extra one");
        assertEquals(1, missing.warnings().size());
        String line = missing.warnings().get(0);
        assertTrue(line.contains("/memberId required") && line.contains("(root) additionalProperties"), line);
        assertFalse(line.contains("SECRET-NAME") || line.contains("member,") || line.contains("member]"),
            "neither the value nor the payload's own member name: " + line);
        assertEquals(0, rows());
    }

    @Test
    void aBestEffortPayloadThatBreaksItsSchemaIsNeitherRegisteredNorSent() {
        List<CanonicalOutboxMessage> sent = new ArrayList<>();
        OwnerOutboxEventBus bestEffortBus = busSendingTo(sent::add);
        IntegrationEvent longNote = heartbeat(Map.of("note", "a note too long"));

        // The caller catches the refusal and its transaction commits: a registered send would leave now.
        List<Refusal> inTransaction = new ArrayList<>();
        inUnitOfWork(OWNER, false, TenantScope.none(), status -> inTransaction.add(
            refusal(() -> bestEffortBus.publishIntegration(longNote), "a BEST_EFFORT event in a transaction")));
        assertSame(Code.PAYLOAD_INVALID, inTransaction.get(0).exception().errorCode());
        assertEquals(List.of(warning(Code.PAYLOAD_INVALID, "Heartbeat", longNote.getEventId(), "schema_violation")
            + " violations=[/note maxLength]"), inTransaction.get(0).warnings());
        assertEquals(List.of(), sent, "nothing was registered to leave after the commit");
        Refusal outside = refusal(() -> bestEffortBus.publishIntegration(longNote), "outside a transaction");
        assertSame(Code.PAYLOAD_INVALID, outside.exception().errorCode());
        assertEquals(List.of(), sent, "nor sent at once");
    }

    @Test
    void aRefusedPayloadRollsTheBusinessChangeBackWithIt() {
        // D239: the exception rolls the Owner's unit of work back (root BRX-RS-ERROR-011); nothing of it commits.
        String members = "owner_members_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbc.execute("CREATE TABLE " + members + " (member_id BIGINT PRIMARY KEY)");
        try {
            IntegrationEvent invalid = memberAccepted(Map.of("memberId", "seven"));
            refusal(() -> inUnitOfWork(OWNER, false, TenantScope.tenant(910001L), status -> {
                jdbc.update("INSERT INTO " + members + " (member_id) VALUES (7)");
                bus.publishIntegration(invalid);
            }), "an event that breaks its schema");
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + members, Integer.class),
                "the business change rolled back");
            assertEquals(0, rows());

            inUnitOfWork(OWNER, false, TenantScope.tenant(910001L), status -> {
                jdbc.update("INSERT INTO " + members + " (member_id) VALUES (7)");
                bus.publishIntegration(new MemberAcceptedEvent("910001"));
            });
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM " + members, Integer.class), "the control");
            assertEquals(1, rows());
        } finally {
            jdbc.execute("DROP TABLE " + members);
        }
    }

    @Test
    void aPayloadOverTheLimitIsRefusedBeforeTheOutboxWithItsSizeAndTheLimit() {
        // Standard-link plan D241, D242; RFC-019 draft MESSAGE-034 items 1 and 2: 262,144 UTF-8 bytes at most.
        IntegrationEvent oneByteMore = charge("ChargeRecorded", chargeOf(PayloadLimit.MAX_BYTES + 1));
        Refusal refusal = refusal(() -> inUnitOfWork(OWNER, false, TenantScope.none(),
            status -> bus.publishIntegration(oneByteMore)), "one byte over the limit");

        assertSame(Code.PAYLOAD_TOO_LARGE, refusal.exception().errorCode());
        assertEquals(Map.of("eventType", "ChargeRecorded", "size", "262145", "limit", "262144"),
            refusal.exception().safeParameters());
        assertNull(refusal.exception().getCause());
        assertEquals(List.of(warning(Code.PAYLOAD_TOO_LARGE, "ChargeRecorded", oneByteMore.getEventId(),
            "payload_too_large") + " size=262145 limit=262144"), refusal.warnings());
        assertEquals(0, rows());

        // Before the outbox, not after: a plugin that catches the refusal and commits leaves no row behind.
        inUnitOfWork(OWNER, false, TenantScope.none(), status -> refusal(
            () -> bus.publishIntegration(oneByteMore), "caught by the plugin, whose unit of work then commits"));
        assertEquals(0, rows(), "nothing was written before the check");

        inUnitOfWork(OWNER, false, TenantScope.none(),
            status -> bus.publishIntegration(charge("ChargeRecorded", chargeOf(PayloadLimit.MAX_BYTES))));
        assertEquals(1, rows(), "a payload of exactly the limit is written");
    }

    @Test
    void aPayloadIsMeasuredAsTheTransportsCarryItBeforeItsSchemaIsChecked() {
        // D242: Java writes 1.0E300 in 7 bytes, the transports carry its 301 digits, so these 900 take 7,225 bytes as
        // written and 271,825 as carried. The payload also breaks its schema, which is checked only after the size.
        IntegrationEvent scores = memberAccepted(new Scores(7, Collections.nCopies(900, 1.0E300)));
        assertEquals(26 + 900 * 7 + 899, ConformanceWorld.utf8Bytes(MessagePayloads.write(scores.payload())));

        Refusal refusal = refusal(() -> inUnitOfWork(OWNER, false, TenantScope.tenant(910001L),
            status -> bus.publishIntegration(scores)), "over the limit as carried");

        assertSame(Code.PAYLOAD_TOO_LARGE, refusal.exception().errorCode(), "the size first, then the schema");
        assertEquals(String.valueOf(26 + 900 * 301 + 899), refusal.exception().safeParameters().get("size"));
        assertEquals(0, rows());
    }

    @Test
    void aBestEffortPayloadOverTheLimitIsNeitherRegisteredNorSent() {
        List<CanonicalOutboxMessage> sent = new ArrayList<>();
        OwnerOutboxEventBus bestEffortBus = busSendingTo(sent::add);
        IntegrationEvent oneByteMore = charge("ChargeNoticed", chargeOf(PayloadLimit.MAX_BYTES + 1));

        // The caller catches the refusal and its transaction commits: a registered send would leave now.
        List<Refusal> inTransaction = new ArrayList<>();
        inUnitOfWork(OWNER, false, TenantScope.none(), status -> inTransaction.add(
            refusal(() -> bestEffortBus.publishIntegration(oneByteMore), "a BEST_EFFORT event in a transaction")));
        assertSame(Code.PAYLOAD_TOO_LARGE, inTransaction.get(0).exception().errorCode());
        assertEquals(List.of(warning(Code.PAYLOAD_TOO_LARGE, "ChargeNoticed", oneByteMore.getEventId(),
            "payload_too_large") + " size=262145 limit=262144"), inTransaction.get(0).warnings());
        assertEquals(List.of(), sent, "nothing was registered to leave after the commit");
        Refusal outside = refusal(() -> bestEffortBus.publishIntegration(oneByteMore), "outside a transaction");
        assertSame(Code.PAYLOAD_TOO_LARGE, outside.exception().errorCode());
        assertEquals(List.of(), sent, "nor sent at once");

        bestEffortBus.publishIntegration(charge("ChargeNoticed", chargeOf(PayloadLimit.MAX_BYTES)));
        assertEquals(1, sent.size(), "a payload of exactly the limit leaves");
        assertEquals(PayloadLimit.MAX_BYTES, ConformanceWorld.utf8Bytes(sent.get(0).payload()));
    }

    @Test
    void aPayloadOverTheLimitRollsTheBusinessChangeBackWithIt() {
        // MESSAGE-034 item 2: refused as MESSAGE-033 item 3 refuses, so nothing of the unit of work commits.
        String members = "owner_members_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbc.execute("CREATE TABLE " + members + " (member_id BIGINT PRIMARY KEY)");
        try {
            IntegrationEvent tooLarge = charge("ChargeRecorded", chargeOf(PayloadLimit.MAX_BYTES + 1));
            refusal(() -> inUnitOfWork(OWNER, false, TenantScope.none(), status -> {
                jdbc.update("INSERT INTO " + members + " (member_id) VALUES (7)");
                bus.publishIntegration(tooLarge);
            }), "an event over the limit");
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + members, Integer.class),
                "the business change rolled back");
            assertEquals(0, rows());
        } finally {
            jdbc.execute("DROP TABLE " + members);
        }
    }

    @Test
    void aPayloadThatDoesNotReadBackIsRefused() {
        // D242: the codec writes a number of any length, its reader takes 1,000 digits at most, so such a payload can
        // be neither measured as carried nor carried.
        IntegrationEvent unreadable = memberAccepted(Map.of("memberId", new BigDecimal("1E+1000")));

        EventPublishException refused = assertRefused(Code.PAYLOAD_INVALID, unreadable, "payload_unreadable",
            () -> inUnitOfWork(OWNER, false, TenantScope.tenant(910001L), status -> bus.publishIntegration(unreadable)),
            "a number of 1,001 digits");
        assertNull(refused.getCause(), "the cause may quote the payload");
        assertEquals(0, rows());
    }

    @Test
    void aPublicationWithoutASchemaOrWithOneThatIsMissingMakesNoBus() {
        // D239: the schemas compile when the bus is made, never at an event.
        PluginManifest.EventPublish unchecked = new PluginManifest.EventPublish();
        unchecked.setEventType("MemberAccepted");
        unchecked.setVersion("1.2.0");
        unchecked.setReliability("CRITICAL");
        IllegalArgumentException noSchema = assertThrows(IllegalArgumentException.class, () -> new OwnerOutboxEventBus(
            OWNER, outbox, List.of(unchecked), SCHEMAS, dataSource, Clock.fixed(NOW, ZoneOffset.UTC)));
        assertEquals(OWNER + " publishes MemberAccepted without a schemaRef", noSchema.getMessage());

        unchecked.setSchemaRef("brix://schemas/test-owner/absent/1.0.0");
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class, () -> new OwnerOutboxEventBus(
            OWNER, outbox, List.of(unchecked), SCHEMAS, dataSource, Clock.fixed(NOW, ZoneOffset.UTC)));
        assertTrue(missing.getMessage().contains("META-INF/brix/schemas/test-owner/absent/1.0.0.json"),
            missing.getMessage());
    }

    /** A MemberAccepted event of tenant 910001 with the given payload. */
    private static IntegrationEvent memberAccepted(Object payload) {
        return new IntegrationEvent(OWNER, "910001") {
            @Override
            public String eventTypeId() {
                return "MemberAccepted";
            }

            @Override
            public String getRoutingKey() {
                return "member-7";
            }

            @Override
            public Object payload() {
                return payload;
            }
        };
    }

    /** A PLATFORM event of the type with the given payload. */
    private static IntegrationEvent charge(String eventType, Object payload) {
        return new IntegrationEvent(OWNER) {
            @Override
            public String eventTypeId() {
                return eventType;
            }

            @Override
            public String getRoutingKey() {
                return "order-1001";
            }

            @Override
            public Object payload() {
                return payload;
            }
        };
    }

    /** The payload vector with a note, which its schema allows of any length, that makes it take exactly the bytes. */
    private static PayloadVectors.Charge chargeOf(int bytes) {
        int around = ConformanceWorld.utf8Bytes(MessagePayloads.write(noted("")));
        return noted(ConformanceWorld.textOfBytes(bytes - around));
    }

    private static PayloadVectors.Charge noted(String note) {
        PayloadVectors.Charge charge = PayloadVectors.CHARGE;
        return new PayloadVectors.Charge(charge.tenantId(), charge.orderId(), charge.attempts(), charge.amount(),
            charge.paidAt(), charge.dueDate(), charge.status(), charge.refunded(), charge.items(), charge.line(), note);
    }

    /** A PLATFORM Heartbeat event with the given payload. */
    private static IntegrationEvent heartbeat(Object payload) {
        return new IntegrationEvent(OWNER) {
            @Override
            public String eventTypeId() {
                return "Heartbeat";
            }

            @Override
            public String getRoutingKey() {
                return "heartbeat";
            }

            @Override
            public Object payload() {
                return payload;
            }
        };
    }

    /** What the bus threw and the WARN lines it logged. */
    private record Refusal(EventPublishException exception, List<String> warnings) {
    }

    /** Runs the work, which the bus must refuse, and keeps the WARN lines the bus logs meanwhile. */
    private static Refusal refusal(Executable work, String what) {
        Logger logger = (Logger) LoggerFactory.getLogger(OwnerOutboxEventBus.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try {
            EventPublishException refused = assertThrows(EventPublishException.class, work, what);
            return new Refusal(refused, logged.list.stream().filter(line -> line.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).toList());
        } finally {
            logger.detachAppender(logged);
        }
    }

    /**
     * The bus refuses the event with the code, the event's type as the one safe parameter, and one WARN line with the
     * reason (standard-link plan queue item 37, D241).
     */
    private static EventPublishException assertRefused(Code code, IntegrationEvent event, String reason, Executable work,
            String what) {
        Refusal refusal = refusal(work, what);
        assertSame(code, refusal.exception().errorCode(), what);
        assertEquals(Map.of("eventType", event.eventTypeId()), refusal.exception().safeParameters(), what);
        assertEquals(List.of(warning(code, event.eventTypeId(), event.getEventId(), reason)), refusal.warnings(), what);
        return refusal.exception();
    }

    private static String warning(Code code, String type, String eventId, String reason) {
        return "event=event.publish_refused code=" + code.wireCode() + " owner=" + OWNER + " type=" + type
            + " event_id=" + eventId + " reason=" + reason;
    }

    /** Runs the work in a transaction bound to {@code owner}, as an owner unit of work binds it. */
    private void inUnitOfWork(
            String owner, boolean readOnly, TenantScope scope, java.util.function.Consumer<TransactionStatus> work) {
        transactions.executeWithoutResult(status -> {
            // A deadline that does not pass during the test.
            OwnerTransactionScope.open(owner, readOnly, status, new TenantScopeState(scope, OwnerTenantTables.none(owner)),
                System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(1), () -> { });
            work.accept(status);
        });
    }

    private int rows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + outbox, Integer.class);
    }
}
