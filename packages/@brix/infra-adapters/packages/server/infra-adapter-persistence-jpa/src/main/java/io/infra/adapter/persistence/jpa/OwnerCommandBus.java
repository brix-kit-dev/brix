/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import javax.sql.DataSource;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;

import io.runtime.orchestrator.command.CommandMessages;
import io.runtime.orchestrator.command.CommandSender;
import io.runtime.orchestrator.command.OutgoingCommand;
import io.runtime.orchestrator.command.SentCommand;
import io.runtime.orchestrator.event.MessagePayloads;
import io.runtime.orchestrator.event.PayloadLimit;
import io.runtime.sdk.capability.CommandReceipt;
import io.runtime.sdk.capability.CommandSubmission;
import io.runtime.sdk.capability.CommandSubmitException;
import io.runtime.sdk.plugin.TraceContext;

/**
 * Where an Owner's typed command clients write (root BRX-RS-MESSAGE-010 to MESSAGE-013; Kafka design §14 K22): each
 * command goes to the Owner's own canonical outbox, as {@code message_kind = COMMAND}, and the relay takes it from
 * there like the Owner's events.
 *
 * <p>Inside the Owner's unit of work the command commits or rolls back with it, and the durable receipt completes
 * after the commit, or exceptionally after a rollback (MESSAGE-012); the unit of work that sent the command cannot
 * wait for it ({@link PendingReceipt}). With no transaction at all the command is written on its own, in a short
 * transaction that ends with the running call and does not begin after it ({@link PlatformStatements}), and the receipt
 * is complete when {@code send} returns. Inside another Owner's transaction, or a read-only one, it is refused: one
 * transaction writes one Owner's data (DATA-008). The runtime builds the
 * envelope: a new command id, this Owner as the producer, the tenant only when the unit of work reaches it, and the
 * contract version of the generated type the client was made for.</p>
 *
 * <p>A command whose payload takes more than 262,144 UTF-8 bytes, as the platform's codec writes it or as the
 * transports carry it, is refused before anything is written (standard-link plan D242; root MESSAGE-034).</p>
 *
 * <p>The Owner's typed clients read their commands' status from here too, until the provider has a record of them
 * (standard-link plan point 7).</p>
 *
 * @author Brix Platform Authors
 * @since 3.3.0
 */
final class OwnerCommandBus implements CommandSender {

    private final String ownerId;
    private final String outbox;
    private final JdbcTemplate jdbc;
    private final PlatformStatements statements;
    private final Clock clock;
    private volatile String payloadPlaceholder;

    OwnerCommandBus(String ownerId, String outbox, DataSource dataSource, PlatformTransactionManager transactionManager,
            Duration transactionTimeout, Clock clock) {
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId must not be null");
        this.outbox = outbox == null ? null : OwnerTenantTables.normalize(outbox);
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource must not be null"));
        this.statements = new PlatformStatements(transactionManager, transactionTimeout, "brix-commands:" + ownerId);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Finds a command in this Owner's outbox (standard-link plan point 7). Its time is when it was queued, published,
     * or parked or discarded, by its status.
     */
    @Override
    public Optional<SentCommand> sent(String commandId) {
        if (outbox == null || commandId == null || commandId.isBlank()) {
            return Optional.empty();
        }
        List<SentCommand> rows = statements.read(ownerId, () -> jdbc.query("SELECT message_type, status, tenant_id,"
                + " last_error_code, created_at,"
                + " available_at, published_at FROM " + outbox + " WHERE message_id = ? AND message_kind = 'COMMAND'",
            (row, number) -> {
                String status = row.getString(2);
                long tenantId = row.getLong(3);
                Long tenant = row.wasNull() ? null : tenantId;
                Timestamp at = switch (status) {
                    case "PUBLISHED" -> row.getTimestamp(7);
                    case "PARKED", "DISCARDED" -> row.getTimestamp(6);
                    default -> row.getTimestamp(5);
                };
                return new SentCommand(commandId, row.getString(1), status, tenant, row.getString(4),
                    at == null ? null : OffsetDateTime.ofInstant(at.toInstant(), ZoneOffset.UTC));
            },
            commandId));
        return rows.stream().findFirst();
    }

    @Override
    public CommandSubmission send(OutgoingCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        if (outbox == null) {
            throw refused(CommandSubmitException.Code.OUTBOX_APPEND_FAILED, command);
        }
        OwnerTransactionScope transaction = OwnerTransactionScope.joinable(ownerId);
        boolean inTransaction = TransactionSynchronizationManager.isActualTransactionActive();
        if (inTransaction && (transaction == null || transaction.readOnly())) {
            // Another Owner's transaction, or a read-only one: the command would be written outside this Owner's.
            throw refused(CommandSubmitException.Code.NO_ACTIVE_TRANSACTION, command);
        }
        Long tenantId = tenantOf(command, transaction);
        String commandId = UUID.randomUUID().toString();
        String payload = column(command);
        TraceContext trace = MessageTrace.current();
        Instant now = clock.instant();
        try {
            statements.joined(() -> jdbc.update("INSERT INTO " + outbox + " (message_id, event_id,"
                    + " message_kind, message_type, event_type,"
                    + " schema_version, reliability, producer_plugin_id, scope, tenant_id, partition_key, occurred_at,"
                    + " correlation_id, causation_id, traceparent, tracestate, payload, status, available_at,"
                    + " attempt_count, created_at)"
                    + " VALUES (?, ?, 'COMMAND', ?, ?, ?, 'STANDARD', ?, ?, ?, ?, ?, ?, ?, ?, ?, " + payloadPlaceholder()
                    + ", 'PENDING', ?, 0, ?)",
                commandId,
                commandId,
                command.commandType(),
                command.commandType(),
                command.type().version(),
                ownerId,
                tenantId == null ? "PLATFORM" : "TENANT",
                tenantId,
                command.partitionKey(),
                Timestamp.from(now),
                commandId,
                null,
                trace.traceparent(),
                trace.tracestate(),
                payload,
                Timestamp.from(now),
                Timestamp.from(now)));
        } catch (RuntimeException failure) {
            // Why the row was not written, so an endpoint can tell a database out of reach (503) or out of time (504)
            // from a defect (500; standard-link plan item 38, D229). A delivery finds a database out of reach among the
            // causes and waits for it.
            throw new CommandSubmitException(CommandSubmitException.Code.OUTBOX_APPEND_FAILED,
                Map.of("commandType", command.commandType(), "reason", WriteFailureReasons.of(failure)),
                PersistenceFailureTranslator.ofStatement(ownerId, failure));
        }
        CommandReceipt receipt =
            new CommandReceipt(commandId, command.commandType(), now, CommandReceipt.Status.QUEUED);
        CompletableFuture<CommandReceipt> durable = PendingReceipt.ofThisThread();
        if (inTransaction) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_COMMITTED) {
                        durable.complete(receipt);
                    } else {
                        durable.completeExceptionally(new CommandSubmitException(
                            CommandSubmitException.Code.TRANSACTION_ROLLED_BACK, Map.of("commandId", commandId), null));
                    }
                }
            });
        } else {
            durable.complete(receipt);
        }
        return new CommandSubmission(commandId, durable);
    }

    /**
     * The command's payload column, once its payload is measured as the platform's codec writes it and as the
     * transports carry it (D242). One over the limit is refused with the command type, its size and the limit only.
     */
    private static String column(OutgoingCommand command) {
        String payload;
        try {
            payload = MessagePayloads.write(command.payload());
        } catch (JacksonException unwritable) {
            throw invalid(command, unwritable);
        }
        PayloadLimit.Measured measured;
        try {
            measured = PayloadLimit.measure(payload);
        } catch (JacksonException unreadable) {
            // Written but not read back, such as a number of more than 1,000 digits: it can be neither measured as
            // carried nor read by its provider. The cause is not kept, as it may quote the payload.
            throw invalid(command, null);
        }
        if (measured.exceeds()) {
            throw new CommandSubmitException(CommandSubmitException.Code.PAYLOAD_TOO_LARGE, Map.of(
                "commandType", command.commandType(),
                "size", String.valueOf(measured.bytes()),
                "limit", String.valueOf(PayloadLimit.MAX_BYTES)), null);
        }
        try {
            return CommandMessages.encode(command.payload(), command.idempotencyKey(), command.actorId());
        } catch (JacksonException unwritable) {
            throw invalid(command, unwritable);
        }
    }

    private static CommandSubmitException invalid(OutgoingCommand command, Throwable cause) {
        return new CommandSubmitException(CommandSubmitException.Code.INVALID_COMMAND,
            Map.of("commandType", command.commandType()), cause);
    }

    private Long tenantOf(OutgoingCommand command, OwnerTransactionScope transaction) {
        if (command.tenantId() == null) {
            return null;
        }
        long tenantId;
        try {
            tenantId = Long.parseLong(command.tenantId());
        } catch (NumberFormatException invalid) {
            throw refused(CommandSubmitException.Code.INVALID_COMMAND, command);
        }
        if (transaction == null || !transaction.tenancy().tenants().contains(tenantId)) {
            throw refused(CommandSubmitException.Code.TENANT_UNREACHED, command);
        }
        return tenantId;
    }

    private CommandSubmitException refused(CommandSubmitException.Code code, OutgoingCommand command) {
        return new CommandSubmitException(code, Map.of("owner", ownerId, "commandType", command.commandType()), null);
    }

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
}
