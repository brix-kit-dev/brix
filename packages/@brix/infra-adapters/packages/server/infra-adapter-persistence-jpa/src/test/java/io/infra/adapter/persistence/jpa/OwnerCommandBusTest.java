/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static io.infra.adapter.persistence.jpa.TestEndpointCalls.EMPTY_OBJECT;
import static io.infra.adapter.persistence.jpa.TestEndpointCalls.NO_TRACE;
import static io.infra.adapter.persistence.jpa.TestEndpointCalls.typed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.command.OutgoingCommand;
import io.runtime.orchestrator.command.SentCommand;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointInvocationBoundary;
import io.runtime.orchestrator.endpoint.EndpointMetrics;
import io.runtime.orchestrator.endpoint.EndpointPolicies;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.EndpointTracing;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.event.DeliveryDeadline;
import io.runtime.orchestrator.event.EventDelivery;
import io.runtime.orchestrator.event.PayloadLimit;
import io.runtime.orchestrator.event.conformance.ConformanceWorld;
import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.sdk.capability.CommandReceipt;
import io.runtime.sdk.capability.CommandSubmission;
import io.runtime.sdk.capability.CommandSubmitException;
import io.runtime.sdk.command.CommandType;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Kafka design §14 K22 (root BRX-RS-MESSAGE-010 to MESSAGE-013): an owner's commands go to its own outbox, with the
 * envelope the runtime builds and a receipt that is durable only after the commit.
 */
class OwnerCommandBusTest {

    private static final String OWNER = "test-owner";
    private static final Instant NOW = Instant.parse("2026-10-30T00:00:00Z");
    private static final String AFTER_THE_COMMIT = "only after the unit of work that sent it commits";

    /** A stock unit: {@code {"sku":"..."}} takes 10 bytes around it. */
    record Reserve(String sku) {
    }

    /** Numbers: {@code {"values":[...]}} takes 13 bytes around them. */
    record Readings(List<Double> values) {
    }

    /** One decimal. */
    record Amount(BigDecimal value) {
    }

    private static final CommandType<Reserve> RESERVE_STOCK = CommandType.of("stock.hold", "1.2.0", Reserve.class);

    private JdbcDataSource h2;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private OwnerCommandBus bus;
    private final String outbox = "test_owner_outbox_" + Long.toHexString(System.nanoTime());

    @BeforeEach
    void setUp() {
        h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:commands-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(h2);
        jdbc.execute("CREATE TABLE " + outbox + " ("
            + "message_id VARCHAR(64) PRIMARY KEY, event_id VARCHAR(64) NOT NULL, message_kind VARCHAR(20) NOT NULL,"
            + " message_type VARCHAR(128) NOT NULL, event_type VARCHAR(128) NOT NULL, schema_version VARCHAR(16) NOT NULL,"
            + " tenant_id BIGINT, partition_key VARCHAR(128) NOT NULL, payload VARCHAR(1048576) NOT NULL,"
            + " reliability VARCHAR(20) NOT NULL, producer_plugin_id VARCHAR(128) NOT NULL, scope VARCHAR(20) NOT NULL,"
            + " correlation_id VARCHAR(128) NOT NULL, causation_id VARCHAR(128), traceparent VARCHAR(128),"
            + " tracestate VARCHAR(512), status VARCHAR(20) NOT NULL, occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,"
            + " available_at TIMESTAMP WITH TIME ZONE NOT NULL, attempt_count INTEGER NOT NULL, claim_owner VARCHAR(128),"
            + " claim_until TIMESTAMP WITH TIME ZONE, published_at TIMESTAMP WITH TIME ZONE, last_error_code VARCHAR(128),"
            + " created_at TIMESTAMP WITH TIME ZONE NOT NULL)");
        transactions = new TransactionTemplate(new DataSourceTransactionManager(h2));
        bus = busOn(h2, outbox);
    }

    @AfterEach
    void dropOutbox() {
        jdbc.execute("DROP TABLE " + outbox);
    }

    @Test
    void aCommandIsQueuedInTheOwnersOutboxAndItsReceiptCompletesAfterTheCommit() {
        CommandSubmission[] submitted = new CommandSubmission[1];

        inUnitOfWork(TenantScope.tenant(910001L), status -> {
            submitted[0] = bus.send(command(new Reserve("sku-1"), "order-7", "910001"));
            assertTrue(!submitted[0].durableReceipt().toCompletableFuture().isDone(), "not before the commit");
        });

        CommandReceipt receipt = submitted[0].durableReceipt().toCompletableFuture().join();
        assertEquals(CommandReceipt.Status.QUEUED, receipt.status());
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM " + outbox + " WHERE message_id = ?",
            submitted[0].commandId());
        assertEquals("COMMAND", row.get("message_kind"));
        assertEquals("stock.hold", row.get("message_type"));
        assertEquals("1.2.0", row.get("schema_version"), "the version of the generated type");
        assertEquals(OWNER, row.get("producer_plugin_id"));
        assertEquals("TENANT", row.get("scope"));
        assertEquals(910001L, ((Number) row.get("tenant_id")).longValue());
        assertEquals("order-7", row.get("partition_key"));
        assertTrue(String.valueOf(row.get("payload")).contains("\"idempotencyKey\":\"order-7\""));
    }

    @Test
    void aRolledBackCommandLeavesNoRowAndItsReceiptFails() {
        CommandSubmission[] submitted = new CommandSubmission[1];

        inUnitOfWork(TenantScope.none(), status -> {
            submitted[0] = bus.send(command(new Reserve("sku-1"), "order-7", null));
            status.setRollbackOnly();
        });

        assertThrows(CompletionException.class, () -> submitted[0].durableReceipt().toCompletableFuture().join());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + outbox, Integer.class));
    }

    @Test
    void theUnitOfWorkThatSentACommandCannotWaitForItsReceipt() {
        // It completes after the commit, so the wait would be for itself, with the connection and the rows it has locked
        // (standard-link plan queue item 43, D279).
        inUnitOfWork(TenantScope.none(), status -> {
            CompletableFuture<CommandReceipt> receipt = reserve().durableReceipt().toCompletableFuture();
            for (CompletableFuture<?> own : List.of(receipt, receipt.copy(), receipt.thenApply(CommandReceipt::commandId),
                    receipt.handle((done, failure) -> done), receipt.whenComplete((done, failure) -> { }),
                    receipt.thenCompose(CompletableFuture::completedFuture),
                    receipt.thenCombine(CompletableFuture.completedFuture(7), (done, other) -> other))) {
                own.orTimeout(10, TimeUnit.SECONDS); // ends a wait that is not refused
                for (Executable wait : List.<Executable>of(own::get, () -> own.get(10, TimeUnit.SECONDS), own::join)) {
                    assertTrue(assertThrows(IllegalStateException.class, wait).getMessage().contains(AFTER_THE_COMMIT));
                }
            }
        });
    }

    @Test
    void anotherThreadAndWhoeverComesAfterTheCommitMayWaitForAReceipt() throws Exception {
        CommandSubmission[] submitted = new CommandSubmission[1];
        List<String> attached = new ArrayList<>();
        CompletableFuture<CommandReceipt> elsewhere = new CompletableFuture<>();
        inUnitOfWork(TenantScope.none(), status -> {
            submitted[0] = reserve();
            CompletableFuture<CommandReceipt> receipt = submitted[0].durableReceipt().toCompletableFuture();
            receipt.thenAccept(done -> attached.add(done.commandId()));
            Thread another = new Thread(() -> {
                try {
                    elsewhere.complete(receipt.get(10, TimeUnit.SECONDS));
                } catch (Exception failure) {
                    elsewhere.completeExceptionally(failure);
                }
            });
            another.start();
            while (another.isAlive() && another.getState() != Thread.State.TIMED_WAITING) {
                Thread.onSpinWait(); // until it waits, or was refused
            }
            assertEquals(List.of(), attached);
        });

        String commandId = submitted[0].commandId();
        assertEquals(commandId, elsewhere.get(10, TimeUnit.SECONDS).commandId());
        assertEquals(List.of(commandId), attached);
        assertEquals(commandId,
            submitted[0].durableReceipt().thenApply(CommandReceipt::commandId).toCompletableFuture().join());
    }

    @Test
    void aStageThatHasItsResultOrWaitsForSomethingElseAfterTheCommitIsNotRefused() throws Exception {
        CommandSubmission[] submitted = new CommandSubmission[1];
        inUnitOfWork(TenantScope.none(), status -> {
            submitted[0] = reserve();
            CompletableFuture<String> answered = submitted[0].durableReceipt().toCompletableFuture()
                .thenApply(CommandReceipt::commandId);
            answered.complete("without the receipt");
            assertEquals("without the receipt", answered.join());
        });

        CompletableFuture<String> other = new CompletableFuture<>();
        CompletableFuture<String> afterTheReceipt = submitted[0].durableReceipt().toCompletableFuture()
            .thenCompose(done -> other);
        Thread waiting = Thread.currentThread();
        Thread completing = new Thread(() -> {
            while (waiting.getState() != Thread.State.TIMED_WAITING) {
                Thread.onSpinWait();
            }
            other.complete("later");
        });
        completing.setDaemon(true);
        completing.start();

        assertEquals("later", afterTheReceipt.get(10, TimeUnit.SECONDS));
    }

    @Test
    void aFutureThatOnlyContainsTheReceiptIsNotRecognized() {
        // The guide lists these as what the check cannot see (Events and Commands, "Commands").
        inUnitOfWork(TenantScope.none(), status -> {
            CompletableFuture<CommandReceipt> receipt = reserve().durableReceipt().toCompletableFuture();
            CompletableFuture<CommandReceipt> another = reserve().durableReceipt().toCompletableFuture();
            CompletableFuture<CommandReceipt> ownFuture = new CompletableFuture<>();
            receipt.thenAccept(ownFuture::complete);
            for (CompletableFuture<?> hiding : List.of(receipt.minimalCompletionStage().toCompletableFuture(),
                    CompletableFuture.completedFuture("order").thenCompose(order -> receipt),
                    CompletableFuture.allOf(receipt, another), CompletableFuture.anyOf(receipt, another), ownFuture)) {
                assertThrows(TimeoutException.class, () -> hiding.get(20, TimeUnit.MILLISECONDS));
            }
        });
    }

    @Test
    void aDeliveryWhoseHandlerReturnsItsOwnReceiptFailsAtOnceAndNotAtItsDeadline() {
        AtomicBoolean cancelled = new AtomicBoolean();

        assertRefusedAtOnce(() -> inUnitOfWork(TenantScope.none(), status -> DeliveryDeadline.await(
            reserve().durableReceipt().thenAccept(done -> { }), Clock.systemUTC(), Instant.now().plusSeconds(20),
            cancelled, EventDelivery.HANDLER_TIMED_OUT)));

        assertFalse(cancelled.get());
    }

    @Test
    void anEndpointThatAnswersWithItsOwnReceiptFailsAtOnceAndNotAtItsDeadline() {
        // The dispatcher waits for the answer inside the unit of work that the boundary opened.
        EndpointInvocationBoundary boundary = new EndpointInvocationBoundary() {
            @Override
            public EndpointResponse invoke(EndpointRoute route, EndpointInvocation<?> invocation,
                    Supplier<EndpointResponse> handlerCall) {
                EndpointResponse[] answer = new EndpointResponse[1];
                inUnitOfWork(TenantScope.none(), status -> answer[0] = handlerCall.get());
                return answer[0];
            }

            @Override
            public <T> T inOwner(EndpointRoute route, String ownerId, Instant deadline, Supplier<T> work) {
                throw new AssertionError("the endpoint replays no results");
            }
        };
        DefaultPluginEndpointDispatcher dispatcher = new DefaultPluginEndpointDispatcher(
            EndpointPolicies.Limits.defaults(Duration.ofSeconds(20)), boundary,
            JsonMapper.builder().build(), EndpointTracing.NOOP, EndpointMetrics.NOOP, () -> null);
        EndpointHandler<JsonNode, Map<String, String>> handler = typed(invocation ->
            reserve().durableReceipt().thenApply(done -> Map.of("commandId", done.commandId())));
        dispatcher.replaceSnapshot(List.of(new EndpointRoute(OWNER, "test.stock.hold.v1", "POST", "/api/test/stock",
            EndpointAccessPolicy.fromDeclaration(Map.of("mode", "anonymous", "policyRef", "approved-anonymous"),
                Map.of("resourcePolicyRef", "public-data"), Map.of("mode", "forbidden")), handler,
            TestEndpointSchemas.any())), TenantGrantTable.empty());

        assertRefusedAtOnce(() -> dispatcher.invoke("POST", "/api/test/stock", EMPTY_OBJECT, Map.of(), Map.of(),
            NO_TRACE));
    }

    /** {@code handled} waits for the receipt of a command it sent: refused long before its 20 s deadline, nothing kept. */
    private void assertRefusedAtOnce(Executable handled) {
        long started = System.nanoTime();
        IllegalStateException refused = assertThrows(IllegalStateException.class, handled);
        assertTrue(refused.getMessage().contains(AFTER_THE_COMMIT), refused::toString);
        assertTrue(Duration.ofNanos(System.nanoTime() - started).toSeconds() < 10, "not at the deadline");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + outbox, Integer.class), "rolled back");
    }

    private CommandSubmission reserve() {
        return bus.send(command(new Reserve("sku-1"), "order-7", null));
    }

    @Test
    void theColumnHoldsThePayloadAndTheKeyAndNamesNoScope() {
        // Root BRX-RS-MESSAGE-014 item 1, convergence list points 45n-2 and 45z: the provider's runtime derives the
        // scope of the key from the sender, the tenant and the command type.
        CommandSubmission submitted = bus.send(command(new Reserve("sku-1"), "o-8", null));

        assertEquals("{\"payload\":{\"sku\":\"sku-1\"},\"idempotencyKey\":\"o-8\"}", jdbc.queryForObject(
            "SELECT payload FROM " + outbox + " WHERE message_id = ?", String.class, submitted.commandId()));
    }

    @Test
    void theRowCarriesTheOrderingKeyAndTheUserTheSenderActsFor() {
        CommandSubmission submitted = bus.send(
            new OutgoingCommand(RESERVE_STOCK, new Reserve("sku-1"), "o-8", "customer-3", null, "u-1"));

        Map<String, Object> row = jdbc.queryForMap("SELECT partition_key, payload FROM " + outbox
            + " WHERE message_id = ?", submitted.commandId());
        assertEquals("customer-3", row.get("partition_key"));
        assertTrue(String.valueOf(row.get("payload")).contains("\"actorId\":\"u-1\""), row::toString);
    }

    @Test
    void aCommandContinuesTheTraceOfTheCurrentCallAndIsCorrelatedByItself() {
        CommandSubmission submitted =
            MessageTraceTest.inACall(() -> bus.send(command(new Reserve("sku-1"), "o-8", null)));

        Map<String, Object> row = jdbc.queryForMap("SELECT traceparent, tracestate, correlation_id FROM " + outbox
            + " WHERE message_id = ?", submitted.commandId());
        assertEquals(MessageTraceTest.CALL.traceparent(), row.get("traceparent"));
        assertEquals(MessageTraceTest.CALL.tracestate(), row.get("tracestate"));
        assertEquals(submitted.commandId(), row.get("correlation_id"));
    }

    @Test
    void aCommandOutsideAnyTransactionIsWrittenOnItsOwn() {
        CommandSubmission submitted = bus.send(command(new Reserve("sku-1"), "o-8", null));

        assertEquals(CommandReceipt.Status.QUEUED, submitted.durableReceipt().toCompletableFuture().join().status());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM " + outbox, Integer.class));
    }

    @Test
    void aSentCommandIsFoundInTheOwnersOutboxWithItsTenantAndTheTimeOfItsStatus() {
        // Standard-link plan point 7: the sender's status starts from its own outbox.
        CommandSubmission[] submitted = new CommandSubmission[1];
        inUnitOfWork(TenantScope.tenant(910001L),
            status -> submitted[0] = bus.send(command(new Reserve("sku-1"), "order-7", "910001")));
        String commandId = submitted[0].commandId();
        OffsetDateTime queued = NOW.atOffset(ZoneOffset.UTC);

        assertEquals(Optional.of(new SentCommand(commandId, "stock.hold", "PENDING", 910001L, null, queued)),
            bus.sent(commandId));

        OffsetDateTime parked = queued.plusMinutes(3);
        jdbc.update("UPDATE " + outbox + " SET status = 'PARKED', last_error_code = 'COMMAND_HANDLER_FAILED',"
            + " available_at = ? WHERE message_id = ?", parked, commandId);
        assertEquals(Optional.of(new SentCommand(commandId, "stock.hold", "PARKED", 910001L, "COMMAND_HANDLER_FAILED",
            parked)), bus.sent(commandId));

        jdbc.update("UPDATE " + outbox + " SET message_kind = 'EVENT' WHERE message_id = ?", commandId);
        assertEquals(Optional.empty(), bus.sent(commandId), "an event is no command");
        assertEquals(Optional.empty(), bus.sent("command-never-sent"));
    }

    @Test
    void aCommandForATenantTheUnitOfWorkDoesNotReachIsRefused() {
        CommandSubmitException refused = assertThrows(CommandSubmitException.class,
            () -> inUnitOfWork(TenantScope.tenant(910001L),
                status -> bus.send(command(new Reserve("sku-1"), "order-7", "910002"))));

        assertEquals(CommandSubmitException.Code.TENANT_UNREACHED, refused.errorCode());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + outbox, Integer.class));
    }

    @Test
    void aCommandInsideAnotherOwnersTransactionIsRefused() {
        // Root BRX-RS-DATA-008: one transaction writes one owner's data.
        CommandSubmitException refused = assertThrows(CommandSubmitException.class,
            () -> transactions.executeWithoutResult(status -> {
                OwnerTransactionScope.open("another-owner", false, status,
                    new TenantScopeState(TenantScope.none(), OwnerTenantTables.none("another-owner")),
                    aMinuteFromNow(), () -> { });
                bus.send(command(new Reserve("sku-1"), "order-7", null));
            }));

        assertEquals(CommandSubmitException.Code.NO_ACTIVE_TRANSACTION, refused.errorCode());
    }

    @Test
    void aRowTheDatabaseCouldNotTakeIsRefusedWithWhy() {
        // Standard-link plan queue item 38, D229: an endpoint answers a database out of reach 503 and a statement out of
        // time 504; any other failure, such as a missing table, is a defect, 500. The command is not written.
        DataSource unreachable = new AbstractDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                throw new SQLException("Connection to db-7.internal:5432 refused", "08001");
            }

            @Override
            public Connection getConnection(String username, String password) throws SQLException {
                return getConnection();
            }
        };
        DataSource outOfTime = new DelegatingDataSource(h2) {
            @Override
            public Connection getConnection() throws SQLException {
                Connection real = super.getConnection();
                return (Connection) Proxy.newProxyInstance(OwnerCommandBusTest.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                        if (method.getName().equals("prepareStatement")) {
                            throw new SQLTimeoutException("canceling statement due to statement timeout", "57014");
                        }
                        try {
                            return method.invoke(real, arguments);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    });
            }
        };

        assertEquals("unavailable", refusedReason(busOn(unreachable, outbox)));
        assertEquals("timeout", refusedReason(busOn(outOfTime, outbox)));
        assertEquals("failure", refusedReason(busOn(h2, "missing_outbox")));
        try (ConnectionAcquisition acquisition = new ConnectionAcquisition()) {
            // The row is the first statement, and the time is up before it asks for a connection (queue item 41, D272).
            LazyConnectionDataSourceProxy lazy = (LazyConnectionDataSourceProxy) acquisition.lazy(h2);
            lazy.setDefaultAutoCommit(true); // So the transaction begins without a connection, as it does on the host.
            OwnerCommandBus late = busOn(lazy, outbox);
            assertEquals("timeout", ConnectionAcquisition.within(Duration.ZERO, () -> refusedReason(late)));
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + outbox, Integer.class));
    }

    @Test
    void aCommandOverTheLimitIsRefusedWithItsSizeAndTheLimitAndNothingIsWritten() {
        // Standard-link plan D241, D242; RFC-019 draft MESSAGE-034 items 1 and 2: 262,144 UTF-8 bytes at most.
        Reserve oneByteMore = new Reserve(ConformanceWorld.textOfBytes(PayloadLimit.MAX_BYTES + 1 - 10));
        CommandSubmitException refused = assertThrows(CommandSubmitException.class, () -> inUnitOfWork(
            TenantScope.none(),
            status -> bus.send(command(oneByteMore, "order-7", null))));

        assertEquals(CommandSubmitException.Code.PAYLOAD_TOO_LARGE, refused.errorCode());
        assertEquals(Map.of("commandType", "stock.hold", "size", "262145", "limit", "262144"),
            refused.safeParameters());
        assertNull(refused.getCause());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + outbox, Integer.class));

        Reserve exactly = new Reserve(ConformanceWorld.textOfBytes(PayloadLimit.MAX_BYTES - 10));
        inUnitOfWork(TenantScope.none(),
            status -> bus.send(command(exactly, "order-8", null)));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM " + outbox, Integer.class),
            "a payload of exactly the limit is written, with its key beside it");
    }

    @Test
    void aCommandIsMeasuredAsTheTransportsCarryIt() {
        // D242: Java writes 1.0E300 in 7 bytes, the transports carry its 301 digits, so these 900 take 7,212 bytes as
        // written and 271,812 as carried.
        CommandSubmitException refused = assertThrows(CommandSubmitException.class,
            () -> bus.send(command(new Readings(Collections.nCopies(900, 1.0E300)), "order-7", null)));

        assertEquals(CommandSubmitException.Code.PAYLOAD_TOO_LARGE, refused.errorCode());
        assertEquals(String.valueOf(13 + 900 * 301 + 899), refused.safeParameters().get("size"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + outbox, Integer.class));
    }

    @Test
    void aCommandWhosePayloadDoesNotReadBackIsInvalid() {
        // D242: the codec writes a number of any length, its reader, and so the provider, takes 1,000 digits at most.
        CommandSubmitException refused = assertThrows(CommandSubmitException.class,
            () -> bus.send(command(new Amount(new BigDecimal("1E+1000")), "order-7", null)));

        assertEquals(CommandSubmitException.Code.INVALID_COMMAND, refused.errorCode());
        assertEquals(Map.of("commandType", "stock.hold"), refused.safeParameters());
        assertNull(refused.getCause(), "the cause may quote the payload");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + outbox, Integer.class));
    }

    private static String refusedReason(OwnerCommandBus refusing) {
        CommandSubmitException refused = assertThrows(CommandSubmitException.class,
            () -> refusing.send(command(new Reserve("sku-1"), "order-7", null)));
        assertEquals(CommandSubmitException.Code.OUTBOX_APPEND_FAILED, refused.errorCode());
        assertEquals("stock.hold", refused.safeParameters().get("commandType"));
        return refused.safeParameters().get("reason");
    }

    private OwnerCommandBus busOn(DataSource dataSource, String table) {
        return new OwnerCommandBus(OWNER, table, dataSource, new DataSourceTransactionManager(dataSource),
            Duration.ofSeconds(5), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    /** What a client of the generated type hands over, whatever the payload. */
    private static OutgoingCommand command(Object payload, String key, String tenantId) {
        return new OutgoingCommand(RESERVE_STOCK, payload, key, null, tenantId, null);
    }

    private void inUnitOfWork(TenantScope scope, java.util.function.Consumer<TransactionStatus> work) {
        transactions.executeWithoutResult(status -> {
            OwnerTransactionScope.open(OWNER, false, status, new TenantScopeState(scope, OwnerTenantTables.none(OWNER)),
                aMinuteFromNow(), () -> { });
            work.accept(status);
        });
    }

    /** A transaction deadline that does not pass during a test, as a {@link System#nanoTime()} value. */
    private static long aMinuteFromNow() {
        return System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
    }
}
