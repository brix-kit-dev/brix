/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;

import io.runtime.manifest.model.PluginManifest;
import io.runtime.orchestrator.event.BestEffortEventSender;
import io.runtime.orchestrator.event.MessagePayloads;
import io.runtime.orchestrator.event.PayloadLimit;
import io.runtime.orchestrator.event.PayloadSchemas;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.EventPublishException;
import io.runtime.sdk.event.DomainEvent;
import io.runtime.sdk.event.EventReliability;
import io.runtime.sdk.event.EventScope;
import io.runtime.sdk.event.IntegrationEvent;

/**
 * Publishes one owner's integration events into its own outbox, in its own transaction (root
 * BRX-RS-MESSAGE-017, MESSAGE-018, MESSAGE-021, MESSAGE-022; P4 design D13).
 *
 * <p>Only the CRITICAL and STANDARD events the owner's manifest declares under {@code events.publishes}
 * are accepted. The envelope is written to the owner's {@code data.outbox} on the connection of the
 * owner's current unit of work, so it commits or rolls back with the business change. Outside that unit
 * of work, including inside another owner's (root BRX-RS-DATA-008) or a read-only one, the publish fails
 * at once. A TENANT event may only name a tenant the transaction already reaches: subscribers run in that
 * tenant's scope, so the producer must not choose it freely. The relay delivers the committed rows.</p>
 *
 * <p>The envelope carries the event's own partition key, its {@link IntegrationEvent#getRoutingKey()}, and its own
 * time: the bus refuses an event of any reliability that names either not, and fills neither in (root
 * BRX-RS-MESSAGE-021; convergence list point 45n-1).</p>
 *
 * <p>Every payload is measured, as the platform's codec writes it and as the transports carry it, and then checked
 * against the schema the manifest declares for its event type, before a CRITICAL or STANDARD event is written to the
 * outbox and before a BEST_EFFORT one is handed to its sender (standard-link plan D239, D240, D242; RFC-019 draft
 * MESSAGE-033, MESSAGE-034). A payload over 262,144 UTF-8 bytes is refused before its schema is checked. The schemas
 * compile when the bus is made, so a publication without a schema, or with one that does not compile, never makes a
 * bus.</p>
 *
 * <p>A refused event raises an {@link EventPublishException} with a stable code, before anything is written or sent,
 * and the bus says why in one WARN line, {@code event=event.publish_refused}, with the code, the owner, the event
 * type, the event id and a reason token, for a payload over the limit its size and the limit, and for a payload that
 * breaks its schema the path and rule of each violation, never a value: the exception carries only its code, the
 * event type, for a payload over the limit its size and the limit, and the cause (root
 * BRX-RS-ERROR-007, ERROR-013), and an endpoint does not log a failure with a known code (standard-link plan queue
 * item 37, D241).</p>
 */
final class OwnerOutboxEventBus implements EventBusCapability {

    private static final Logger log = LoggerFactory.getLogger(OwnerOutboxEventBus.class);

    private static final String MDC_CORRELATION_ID = "correlationId";
    private static final String MDC_TRACEPARENT = "traceparent";
    private static final String MDC_TRACESTATE = "tracestate";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String ownerId;
    private final String outbox;
    private final Supplier<BestEffortEventSender> bestEffort;
    private final Map<String, PluginManifest.EventPublish> publications;
    private final Map<String, PayloadSchemas.Compiled> schemas;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private volatile String payloadPlaceholder;

    OwnerOutboxEventBus(
            String ownerId,
            String outbox,
            List<PluginManifest.EventPublish> publications,
            ClassLoader schemaClasses,
            DataSource dataSource,
            Clock clock) {
        this(ownerId, outbox, publications, schemaClasses, dataSource, clock, () -> null);
    }

    /**
     * Creates the Owner's event bus.
     *
     * @param outbox the Owner's {@code data.outbox}, or {@code null} when it publishes BEST_EFFORT events only
     * @param publications the events the Owner's manifest declares under {@code events.publishes}
     * @param schemaClasses the class path that holds the schema each publication's {@code schemaRef} names
     * @param bestEffort sends the Owner's BEST_EFFORT events; it may supply {@code null}, and they are dropped
     * @throws IllegalArgumentException when a publication declares no schema, or its schema is missing or does not
     *     compile
     */
    OwnerOutboxEventBus(
            String ownerId,
            String outbox,
            List<PluginManifest.EventPublish> publications,
            ClassLoader schemaClasses,
            DataSource dataSource,
            Clock clock,
            Supplier<BestEffortEventSender> bestEffort) {
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId must not be null");
        this.outbox = outbox == null ? null : OwnerTenantTables.normalize(outbox);
        if (this.outbox != null && !this.outbox.matches("[a-z][a-z0-9_]{0,62}")) {
            throw new IllegalArgumentException(ownerId + " declares an invalid data.outbox: " + outbox);
        }
        this.bestEffort = Objects.requireNonNull(bestEffort, "bestEffort must not be null");
        this.publications = publications.stream()
            .collect(Collectors.toUnmodifiableMap(PluginManifest.EventPublish::getEventType, Function.identity()));
        this.schemas = compile(ownerId, this.publications.values(), schemaClasses);
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource must not be null"));
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public void publish(DomainEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        // Domain events stay inside their plugin (root §6.1). A domain event has no declared type, so the exception
        // names none; the log names its class.
        logRefusal(EventPublishException.Code.INVALID_EVENT, event.getEventType(), event.getEventId(), "domain_event",
            null);
        throw new EventPublishException(EventPublishException.Code.INVALID_EVENT, Map.of(), null);
    }

    @Override
    public void publishIntegration(IntegrationEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        String eventType = event.eventTypeId();
        PluginManifest.EventPublish publication = publications.get(eventType);
        if (publication == null) {
            throw refused(EventPublishException.Code.UNDECLARED_EVENT, event, "not_declared", null);
        }
        EventReliability reliability = reliability(event, publication);
        String partitionKey = event.getRoutingKey();
        if (partitionKey == null || partitionKey.isBlank()) {
            throw refused(EventPublishException.Code.INVALID_EVENT, event, "partition_key_missing", null);
        }
        Instant occurredAt = event.getTimestamp();
        if (occurredAt == null) {
            throw refused(EventPublishException.Code.INVALID_EVENT, event, "occurred_at_missing", null);
        }
        if (reliability == EventReliability.BEST_EFFORT) {
            publishBestEffort(event, eventType, publication, partitionKey, occurredAt);
            return;
        }
        if (outbox == null) {
            // CRITICAL and STANDARD events need the owner's data.outbox.
            throw refused(EventPublishException.Code.UNDECLARED_EVENT, event, "no_outbox", null);
        }
        OwnerTransactionScope transaction = OwnerTransactionScope.joinable(ownerId);
        if (transaction == null) {
            // No transaction, or one this owner did not open (root BRX-RS-DATA-008).
            throw refused(EventPublishException.Code.NO_ACTIVE_TRANSACTION, event, "no_unit_of_work", null);
        }
        if (transaction.readOnly()) {
            throw refused(EventPublishException.Code.NO_ACTIVE_TRANSACTION, event, "read_only", null);
        }
        EventScope scope = event.scope();
        Long tenantId = tenantOf(event, scope, transaction);
        String payload = checkedPayload(event);
        Instant now = clock.instant();
        jdbc.update("INSERT INTO " + outbox + " (message_id, event_id, message_kind, message_type, event_type,"
                + " schema_version, reliability, producer_plugin_id, scope, tenant_id, partition_key, occurred_at,"
                + " correlation_id, causation_id, traceparent, tracestate, payload, status, available_at,"
                + " attempt_count, created_at)"
                + " VALUES (?, ?, 'EVENT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, " + payloadPlaceholder()
                + ", 'PENDING', ?, 0, ?)",
            event.getEventId(),
            event.getEventId(),
            eventType,
            eventType,
            publication.getVersion(),
            reliability.name(),
            ownerId,
            scope.name(),
            tenantId,
            partitionKey,
            Timestamp.from(occurredAt),
            firstText(event.getCorrelationId(), MDC.get(MDC_CORRELATION_ID), event.getEventId()),
            event.getCausationId(),
            traceparent(event.getTraceId()),
            MDC.get(MDC_TRACESTATE),
            payload,
            Timestamp.from(now),
            Timestamp.from(now));
    }

    /**
     * Sends a BEST_EFFORT event without the outbox (root BRX-RS-MESSAGE-019; Kafka design §14 K21). The runtime
     * binds the producer, and the tenant of a TENANT event must be one the Owner's unit of work reaches, as for the
     * outbox's events: the envelope is the runtime's, not what the event says about itself (multi-tenant §10).
     * Inside a transaction the event leaves after it commits, and not at all when it rolls back.
     */
    private void publishBestEffort(IntegrationEvent event, String eventType, PluginManifest.EventPublish publication,
            String partitionKey, Instant occurredAt) {
        EventScope scope = event.scope();
        Long tenantId = null;
        if (scope == EventScope.TENANT) {
            OwnerTransactionScope transaction = OwnerTransactionScope.joinable(ownerId);
            if (transaction == null) {
                // A TENANT event names a tenant only a unit of work of this owner can vouch for.
                throw refused(EventPublishException.Code.NO_ACTIVE_TRANSACTION, event, "no_unit_of_work", null);
            }
            tenantId = tenantOf(event, scope, transaction);
        } else if (scope != EventScope.PLATFORM) {
            throw refused(EventPublishException.Code.INVALID_EVENT, event, "scope_invalid", null);
        }
        String payload = checkedPayload(event);
        CanonicalOutboxMessage message = new CanonicalOutboxMessage(
            event.getEventId(),
            event.getEventId(),
            "EVENT",
            eventType,
            publication.getVersion(),
            EventReliability.BEST_EFFORT.name(),
            ownerId,
            scope.name(),
            tenantId,
            partitionKey,
            OffsetDateTime.ofInstant(occurredAt, ZoneOffset.UTC),
            firstText(event.getCorrelationId(), MDC.get(MDC_CORRELATION_ID), event.getEventId()),
            event.getCausationId(),
            traceparent(event.getTraceId()),
            MDC.get(MDC_TRACESTATE),
            payload,
            0);
        Runnable send = () -> {
            BestEffortEventSender sender = bestEffort.get();
            if (sender == null) {
                log.warn("event=event.best_effort_dropped type={} event_id={} reason=no_sender", eventType,
                    event.getEventId());
                return;
            }
            sender.send(message);
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }

    private Long tenantOf(IntegrationEvent event, EventScope scope, OwnerTransactionScope transaction) {
        String declared = event.getTenantId();
        if (scope == EventScope.PLATFORM) {
            if (declared != null && !declared.isBlank()) {
                throw refused(EventPublishException.Code.INVALID_EVENT, event, "platform_with_tenant", null);
            }
            return null;
        }
        if (scope != EventScope.TENANT) {
            throw refused(EventPublishException.Code.INVALID_EVENT, event, "scope_invalid", null);
        }
        long tenantId;
        try {
            tenantId = Long.parseLong(declared);
        } catch (NumberFormatException invalid) {
            // Not kept as the cause: its message would put the value in the log.
            throw refused(EventPublishException.Code.INVALID_EVENT, event, "tenant_not_numeric", null);
        }
        if (!transaction.tenancy().tenants().contains(tenantId)) {
            throw refused(EventPublishException.Code.TENANT_UNREACHED, event, "tenant_unreached", null);
        }
        return tenantId;
    }

    private EventReliability reliability(IntegrationEvent event, PluginManifest.EventPublish publication) {
        try {
            // As the manifest writes it, which its check takes in capitals only (convergence list point 45n-1).
            return EventReliability.valueOf(publication.getReliability());
        } catch (RuntimeException invalid) {
            throw refused(EventPublishException.Code.UNDECLARED_EVENT, event, "reliability_invalid", null);
        }
    }

    private String payload(IntegrationEvent event) {
        Object payload;
        try {
            payload = event.payload();
        } catch (UnsupportedOperationException none) {
            // The default payload(): the event defines none for the outbox to record.
            throw refused(EventPublishException.Code.PAYLOAD_INVALID, event, "payload_missing", none);
        }
        try {
            return MessagePayloads.write(payload);
        } catch (JacksonException unwritable) {
            throw refused(EventPublishException.Code.PAYLOAD_INVALID, event, "payload_unwritable", unwritable);
        }
    }

    /**
     * The payload as the platform's codec writes it, measured first and then checked against the schema its
     * publication declares (D239, D240, D242). One over the limit or one that breaks a rule is refused before it is
     * written or sent; the WARN line gives the size and the limit, or names each violation by its path and rule, never
     * by a value.
     */
    private String checkedPayload(IntegrationEvent event) {
        String payload = payload(event);
        String eventType = event.eventTypeId();
        PayloadLimit.Measured measured;
        try {
            measured = PayloadLimit.measure(payload);
        } catch (JacksonException unreadable) {
            // Written but not read back, such as a number of more than 1,000 digits: it can be neither measured as
            // carried nor carried (D242). The cause is not kept, as it may quote the payload.
            throw refused(EventPublishException.Code.PAYLOAD_INVALID, event, "payload_unreadable", null);
        }
        if (measured.exceeds()) {
            log.warn("event=event.publish_refused code={} owner={} type={} event_id={} reason=payload_too_large"
                + " size={} limit={}", EventPublishException.Code.PAYLOAD_TOO_LARGE.wireCode(), ownerId, eventType,
                event.getEventId(), measured.bytes(), PayloadLimit.MAX_BYTES);
            throw new EventPublishException(EventPublishException.Code.PAYLOAD_TOO_LARGE, Map.of(
                "eventType", String.valueOf(eventType),
                "size", String.valueOf(measured.bytes()),
                "limit", String.valueOf(PayloadLimit.MAX_BYTES)), null);
        }
        List<PayloadSchemas.Violation> violations = schemas.get(eventType).violations(measured.tree());
        if (!violations.isEmpty()) {
            log.warn("event=event.publish_refused code={} owner={} type={} event_id={} reason=schema_violation"
                + " violations={}", EventPublishException.Code.PAYLOAD_INVALID.wireCode(), ownerId, eventType,
                event.getEventId(), violations);
            throw new EventPublishException(EventPublishException.Code.PAYLOAD_INVALID,
                Map.of("eventType", String.valueOf(eventType)), null);
        }
        return payload;
    }

    /** Compiles the schema of each publication once, when the bus is made (D239). */
    private static Map<String, PayloadSchemas.Compiled> compile(String ownerId,
            java.util.Collection<PluginManifest.EventPublish> publications, ClassLoader schemaClasses) {
        Objects.requireNonNull(schemaClasses, "schemaClasses must not be null");
        Map<String, PayloadSchemas.Compiled> compiled = new LinkedHashMap<>();
        for (PluginManifest.EventPublish publication : publications) {
            String schemaRef = publication.getSchemaRef();
            if (schemaRef == null || schemaRef.isBlank()) {
                throw new IllegalArgumentException(ownerId + " publishes " + publication.getEventType()
                    + " without a schemaRef");
            }
            compiled.put(publication.getEventType(), PayloadSchemas.compile(schemaClasses, schemaRef.trim()));
        }
        return Map.copyOf(compiled);
    }

    /** PostgreSQL stores the payload as JSONB and needs the bound text cast; H2 and others take it as is. */
    private String payloadPlaceholder() {
        String placeholder = payloadPlaceholder;
        if (placeholder == null) {
            String product = jdbc.execute((ConnectionCallback<String>) connection ->
                connection.getMetaData().getDatabaseProductName());
            placeholder = product != null && product.toLowerCase(Locale.ROOT).contains("postgresql")
                ? "CAST(? AS JSONB)"
                : "?";
            payloadPlaceholder = placeholder;
        }
        return placeholder;
    }

    /**
     * Refuses the event with its code, the event type as its safe parameter and the cause, and logs why (D241).
     *
     * @param reason a fixed token that says which check refused it, never a value of the event
     */
    private EventPublishException refused(EventPublishException.Code code, IntegrationEvent event, String reason,
            Throwable cause) {
        String eventType = event.eventTypeId();
        logRefusal(code, eventType, event.getEventId(), reason, cause);
        return new EventPublishException(code, Map.of("eventType", String.valueOf(eventType)), cause);
    }

    /** The WARN line of a refusal, with the cause's stack when there is one. */
    private void logRefusal(EventPublishException.Code code, String eventType, String eventId, String reason,
            Throwable cause) {
        log.warn("event=event.publish_refused code={} owner={} type={} event_id={} reason={}", code.wireCode(),
            ownerId, eventType, eventId, reason, cause);
    }

    private static String traceparent(String traceId) {
        String current = MDC.get(MDC_TRACEPARENT);
        if (isTraceparent(current)) {
            return current;
        }
        if (isTraceparent(traceId)) {
            return traceId;
        }
        String trace = traceId != null && traceId.matches("[0-9a-f]{32}") && !traceId.matches("0{32}")
            ? traceId
            : randomHex(16);
        return "00-" + trace + "-" + randomHex(8) + "-01";
    }

    private static boolean isTraceparent(String value) {
        return value != null
            && value.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
            && !value.substring(3, 35).matches("0{32}")
            && !value.substring(36, 52).matches("0{16}");
    }

    private static String randomHex(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return HexFormat.of().formatHex(buffer);
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
