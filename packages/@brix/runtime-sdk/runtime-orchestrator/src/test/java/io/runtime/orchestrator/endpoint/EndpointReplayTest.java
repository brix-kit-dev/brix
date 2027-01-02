/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static io.runtime.orchestrator.endpoint.TestEndpointCalls.NO_TRACE;
import static io.runtime.orchestrator.endpoint.TestEndpointCalls.bodyOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import tools.jackson.databind.json.JsonMapper;

import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointHandlingException;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.IdempotencyContext;

/**
 * An endpoint that declares {@code idempotency.mode: required} (root BRX-RS-MANIFEST-018, MANIFEST-022; standard-link
 * plan point 10a; idempotency design §5.4, D72 to D77): the first call keeps its answer with its work, a repeated call
 * gets it again without running the handler, and everything else is refused before the handler.
 */
class EndpointReplayTest {

    private static final String PATH = "/api/test/things";
    private static final String REQUEST = TestEndpointContracts.ANY_REQUEST;
    private static final String THING = "brix://schemas/test-endpoints/thing/1.0.0";
    private static final String CREATE = "things:create";
    private static final Map<String, Object> LAMP = Map.of("name", "lamp", "size", 2);

    record CreateThing(String name, Integer size) {
    }

    record Thing(String id, String name) {
    }

    private final Records records = new Records();
    private final UnitOfWork unitOfWork = new UnitOfWork();
    private final List<String> outcomes = new ArrayList<>();
    private final List<EndpointInvocation<?>> handled = new ArrayList<>();
    private final AtomicReference<RuntimeException> failure = new AtomicReference<>();
    /** How long the handler works before it answers. */
    private final AtomicReference<Duration> delay = new AtomicReference<>(Duration.ZERO);
    private final EndpointMetrics metrics = new EndpointMetrics() {
        @Override
        public void finished(String pluginId, String endpointId, String outcome, Duration took) {
            outcomes.add(outcome);
        }
    };

    final class CreateHandler implements EndpointHandler<CreateThing, Thing> {
        @Override
        public CompletionStage<Thing> handle(EndpointInvocation<CreateThing> invocation) {
            handled.add(invocation);
            if (failure.get() != null) {
                throw failure.get();
            }
            pause(delay.get());
            return CompletableFuture.completedFuture(new Thing("t-" + handled.size(), invocation.body().name()));
        }
    }

    @Test
    void theFirstCallRunsTheHandlerAndKeepsItsAnswerWithItsWork() {
        EndpointResponse answer = dispatcher().invoke("POST", PATH, bodyOf(LAMP), Map.of(),
            caller("k-1"), NO_TRACE);
        assertFalse(answer.replayed());

        assertEquals(201, answer.status());
        assertEquals("t-1", answer.body().get("id").asString());
        assertEquals(List.of("ok"), outcomes);
        OwnerEndpointIdempotency.Key key = new OwnerEndpointIdempotency.Key("test-plugin/things.create.v1", "42|u-1",
            "k-1");
        OwnerEndpointIdempotency.Held kept = records.committed.get(key);
        assertEquals(201, kept.status());
        assertEquals("{\"id\":\"t-1\",\"name\":\"lamp\"}", kept.body());
        assertTrue(kept.fingerprint().matches("[0-9a-f]{64}"), kept.fingerprint());
        assertEquals(42L, records.tenantId);
        assertEquals(Duration.ofHours(24), records.retention);
        assertEquals("test-plugin", records.ownerId);
    }

    @Test
    void theHandlerSeesTheKeyOfItsCall() {
        dispatcher().invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k-1"), NO_TRACE);

        assertEquals(Optional.of(new IdempotencyContext("42|u-1", "k-1")), handled.get(0).idempotency());
    }

    @Test
    void aRepeatedCallGetsTheFirstAnswerAgainWithoutRunningTheHandler() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k-1"), NO_TRACE);

        EndpointResponse again = TestEndpointHandlers.replayed(
            dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k-1"), NO_TRACE));

        assertEquals(201, again.status());
        assertEquals("t-1", again.body().get("id").asString());
        assertEquals(1, handled.size());
        assertEquals(List.of("ok", "replayed"), outcomes);
    }

    @Test
    void theSameContentWrittenAnotherWayIsTheSameRequest() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("name", "lamp");
        first.put("size", null);
        dispatcher.invoke("POST", PATH, bodyOf(first), Map.of(), caller("k-1"), NO_TRACE);

        TestEndpointHandlers.replayed(dispatcher.invoke("POST", PATH, bodyOf(Map.of("name", "lamp")), Map.of(),
            caller("k-1"), NO_TRACE));

        assertEquals(1, handled.size());
    }

    @Test
    void otherContentUnderAKeyIsRefusedBeforeTheHandler() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k-1"), NO_TRACE);

        EndpointIdempotencyRefusedException refused = assertThrows(EndpointIdempotencyRefusedException.class,
            () -> dispatcher.invoke("POST", PATH, bodyOf(Map.of("name", "desk", "size", 2)), Map.of(), caller("k-1"),
                NO_TRACE));

        assertEquals(422, EndpointFailures.of(refused).status());
        assertEquals("endpoint.idempotency_conflict", refused.errorCode().wireCode());
        assertEquals(1, handled.size());
    }

    @Test
    void aCallWhileAnotherWithTheKeyRunsIsRefusedAtOnce() {
        records.anotherCallRunning = true;

        EndpointIdempotencyRefusedException refused = assertThrows(EndpointIdempotencyRefusedException.class,
            () -> dispatcher().invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k-1"), NO_TRACE));

        assertEquals(409, EndpointFailures.of(refused).status());
        assertEquals("endpoint.idempotency_in_progress", refused.errorCode().wireCode());
        assertTrue(handled.isEmpty());
        assertEquals(List.of("conflict"), outcomes);
    }

    @Test
    void aCallWithoutAKeyNeverReachesItsUnitOfWork() {
        EndpointIdempotencyRefusedException refused = assertThrows(EndpointIdempotencyRefusedException.class,
            () -> dispatcher().invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller(null), NO_TRACE));

        assertEquals(400, EndpointFailures.of(refused).status());
        assertEquals("endpoint.idempotency_key_required", refused.errorCode().wireCode());
        assertEquals(0, unitOfWork.began);
        assertTrue(handled.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"with space", "ключ", " "})
    void aKeyOfOtherCharactersIsRefused(String key) {
        EndpointIdempotencyRefusedException refused = assertThrows(EndpointIdempotencyRefusedException.class,
            () -> dispatcher().invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller(key), NO_TRACE));

        assertEquals(400, EndpointFailures.of(refused).status());
        assertEquals(0, unitOfWork.began);
    }

    @Test
    void aKeyFitsItsColumn() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();

        dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k".repeat(128)), NO_TRACE);

        assertThrows(EndpointIdempotencyRefusedException.class,
            () -> dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k".repeat(129)), NO_TRACE));
        assertEquals(1, handled.size());
    }

    @Test
    void aKeyBelongsToItsTenantAndItsCaller() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k-1"), NO_TRACE);

        dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("u-2", "42", "k-1"), NO_TRACE);
        dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("u-1", "43", "k-1"), NO_TRACE);
        dispatcher(route(contract(201), TestEndpointAccessPolicies.platform(CREATE)), Duration.ofSeconds(5)).invoke(
            "POST", PATH, bodyOf(LAMP), Map.of(),
            withKey(TestEndpointAccessPolicies.platformCaller("u-1", CREATE), "k-1"), NO_TRACE);

        assertEquals(4, handled.size());
        assertTrue(records.committed.keySet().stream().anyMatch(key -> key.scope().equals("platform|u-1")),
            records.committed.keySet().toString());
    }

    @Test
    void aCallerTooLongForTheScopeColumnIsKeptAsItsHash() {
        dispatcher().invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("u".repeat(200), "42", "k-1"), NO_TRACE);

        String scope = records.committed.keySet().iterator().next().scope();
        assertTrue(scope.startsWith("sha256:") && scope.length() <= 128, scope);
    }

    @Test
    void aCallThatFailsKeepsNothingAndCanBeTriedAgain() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        failure.set(new EndpointHandlingException(409, "things.taken", "things.taken"));
        assertThrows(EndpointHandlingException.class,
            () -> dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k-1"), NO_TRACE));
        assertTrue(records.committed.isEmpty());

        failure.set(null);
        EndpointResponse answer = dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(),
            caller("k-1"), NO_TRACE);
        assertFalse(answer.replayed());

        assertEquals(201, answer.status());
        assertEquals(2, handled.size());
    }

    @Test
    void aCallWhoseHandlerAnswersAfterTheDeadlineKeepsNothingAndCanBeTriedAgain() {
        // Standard-link plan queue item 6 (D122): the key and the answer would have committed with the late work.
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(contract(201),
            Duration.ofMillis(200));
        delay.set(Duration.ofMillis(300));
        assertThrows(EndpointDeadlineExceededException.class,
            () -> dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k-1"), NO_TRACE));
        assertTrue(records.committed.isEmpty());
        assertTrue(handled.get(0).cancellation().isCancelled());
        assertEquals(List.of("deadline_exceeded"), outcomes);

        delay.set(Duration.ZERO);
        EndpointResponse answer = dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(),
            caller("k-1"), NO_TRACE);
        assertFalse(answer.replayed());

        assertEquals(201, answer.status());
        assertEquals(2, handled.size());
    }

    @Test
    void anAnswerTooLargeToKeepFailsTheCallAndItsWork() {
        // Design D76: the limit is on the answer as JSON, which here repeats the whole name.
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        Map<String, Object> large = Map.of("name", "x".repeat(EndpointReplay.MAX_BODY_BYTES));

        IllegalStateException failed = assertThrows(IllegalStateException.class,
            () -> dispatcher.invoke("POST", PATH, bodyOf(large), Map.of(), caller("k-1"), NO_TRACE));

        assertTrue(failed.getMessage().contains("65536"), failed.getMessage());
        assertTrue(records.committed.isEmpty());
        assertEquals(500, EndpointFailures.of(failed).status());
    }

    @Test
    void anAnswerUpToTheLimitIsKept() {
        String envelope = "{\"id\":\"t-1\",\"name\":\"\"}";
        Map<String, Object> largest = Map.of("name", "x".repeat(EndpointReplay.MAX_BODY_BYTES - envelope.length()));

        dispatcher().invoke("POST", PATH, bodyOf(largest), Map.of(), caller("k-1"), NO_TRACE);

        assertEquals(EndpointReplay.MAX_BODY_BYTES, records.committed.values().iterator().next().body().length());
    }

    @Test
    void anAnswerWithoutABodyIsReplayedWithoutOne() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(contract(204));
        dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k-1"), NO_TRACE);

        EndpointResponse again = TestEndpointHandlers.replayed(
            dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller("k-1"), NO_TRACE));

        assertEquals(204, again.status());
        assertNull(again.body());
    }

    @Test
    void anEndpointThatDoesNotReplayTakesNoKey() {
        dispatcher(new EndpointContract(REQUEST, THING, 201)).invoke("POST", PATH, bodyOf(LAMP), Map.of(),
            caller("k-1"), NO_TRACE);

        assertEquals(Optional.empty(), handled.get(0).idempotency());
        assertTrue(records.committed.isEmpty());
        assertNull(records.ownerId);
    }

    @Test
    void theCallerIsCheckedBeforeTheKey() {
        // Root BRX-RS-MANIFEST-022: authentication comes before the idempotency admission.
        assertThrows(EndpointAccessDeniedException.class,
            () -> dispatcher().invoke("POST", PATH, bodyOf(LAMP), Map.of(), Map.of(), NO_TRACE));
    }

    /** Root BRX-RS-SECURITY-015: whoever confirms who they are sends the same call again, with the same key. */
    @Test
    void whoHasToConfirmWhoTheyAreUsesNoKey() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route(contract(201),
            EndpointAccessPolicy.fromDeclaration(
                Map.of("mode", "required", "policyRef", "tenant-actor",
                    "stepUp", Map.of("acr", "brix:aal2", "maxAgePolicyRef", "staff-step-up")),
                Map.of("permissions", List.of(CREATE), "decision", "all", "resourcePolicyRef", "granted-scope"),
                Map.of("mode", "required", "sourcePolicyRef", "authenticated-tenant"))), Duration.ofSeconds(5));
        Map<String, List<String>> caller = new LinkedHashMap<>(caller("k-1"));

        assertEquals("auth.step_up_required", assertThrows(EndpointAccessDeniedException.class,
            () -> dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller, NO_TRACE)).errorCode());
        assertEquals(0, unitOfWork.began);
        assertTrue(records.committed.isEmpty());

        caller.put("x-auth-acr", List.of("brix:aal2"));
        caller.put("x-auth-time", List.of(Instant.now().toString()));
        assertEquals(201, dispatcher.invoke("POST", PATH, bodyOf(LAMP), Map.of(), caller, NO_TRACE).status());
        assertEquals(List.of("step_up_required", "ok"), outcomes);
    }

    @Test
    void aHostWithoutTheRecordsRefusesARouteThatReplays() {
        DefaultPluginEndpointDispatcher dispatcher = new DefaultPluginEndpointDispatcher(
            EndpointPolicies.Limits.defaults(Duration.ofSeconds(5)), unitOfWork, JsonMapper.builder().build(),
            EndpointTracing.NOOP, metrics, () -> null);

        assertThrows(IllegalStateException.class, () -> dispatcher.replaceSnapshot(List.of(
            route(contract(201))), TenantGrantTable.empty()));
    }

    @Test
    void theRetentionPolicyIsOneTheRuntimeKnows() {
        assertEquals(Duration.ofHours(24), EndpointPolicies.retention("idempotency-24h"));
        for (String unknown : new String[] {"idempotency-forever", "", null}) {
            assertThrows(IllegalArgumentException.class, () -> EndpointPolicies.retention(unknown));
        }
    }

    private static Map<String, List<String>> caller(String key) {
        return caller("u-1", "42", key);
    }

    private static Map<String, List<String>> caller(String actor, String tenant, String key) {
        return withKey(TestEndpointAccessPolicies.tenantOwner(actor, tenant), key);
    }

    private static Map<String, List<String>> withKey(Map<String, List<String>> verified, String key) {
        Map<String, List<String>> headers = new HashMap<>(verified);
        if (key != null) {
            headers.put("Idempotency-Key", List.of(key));
        }
        return headers;
    }

    /** The contract of an endpoint whose results are replayed. */
    private static EndpointContract contract(int status) {
        return new EndpointContract(REQUEST, status == 204 ? TestEndpointContracts.NO_CONTENT : THING, status,
            EndpointPolicies.TIMEOUT_DEFAULT, new EndpointContract.Replay("things.create.v1", Duration.ofHours(24)));
    }

    private DefaultPluginEndpointDispatcher dispatcher() {
        return dispatcher(contract(201));
    }

    private DefaultPluginEndpointDispatcher dispatcher(EndpointContract contract) {
        return dispatcher(contract, Duration.ofSeconds(5));
    }

    private DefaultPluginEndpointDispatcher dispatcher(EndpointContract contract, Duration deadline) {
        return dispatcher(route(contract), deadline);
    }

    private DefaultPluginEndpointDispatcher dispatcher(EndpointRoute route, Duration deadline) {
        DefaultPluginEndpointDispatcher dispatcher = new DefaultPluginEndpointDispatcher(
            EndpointPolicies.Limits.defaults(deadline), unitOfWork, JsonMapper.builder().build(),
            EndpointTracing.NOOP, metrics, () -> records);
        dispatcher.replaceSnapshot(List.of(route), TestEndpointAccessPolicies.ownerGrants(CREATE));
        return dispatcher;
    }

    private EndpointRoute route(EndpointContract contract) {
        return route(contract, TestEndpointAccessPolicies.tenantActor(CREATE));
    }

    private EndpointRoute route(EndpointContract contract, EndpointAccessPolicy access) {
        return new EndpointRoute("test-plugin", "test.endpoint.v1", "POST", PATH, access, new CreateHandler(),
            contract);
    }

    /** Works on for so long, as a handler does that does not look at the interrupt it gets at its deadline. */
    private static void pause(Duration duration) {
        long end = System.nanoTime() + duration.toNanos();
        while (System.nanoTime() - end < 0) {
            LockSupport.parkNanos(end - System.nanoTime());
        }
    }

    /** A unit of work: what the call wrote to the records commits when it returns, and goes when it throws. */
    private final class UnitOfWork implements TestEndpointCalls.Direct {

        private int began;

        @Override
        public EndpointResponse invoke(EndpointRoute route, EndpointInvocation<?> invocation,
                Supplier<EndpointResponse> handlerCall) {
            began++;
            try {
                EndpointResponse answer = handlerCall.get();
                records.committed.putAll(records.open);
                return answer;
            } finally {
                records.open.clear();
            }
        }
    }

    /** The owner's table, with what the open unit of work has written apart from what committed. */
    private static final class Records implements OwnerEndpointIdempotency {

        private final Map<Key, Held> committed = new HashMap<>();
        private final Map<Key, Held> open = new HashMap<>();
        private boolean anotherCallRunning;
        private String ownerId;
        private Long tenantId;
        private Duration retention;

        @Override
        public Reservation reserve(String owner, Key key, String fingerprint, Long tenant, String traceId,
                Duration kept) {
            ownerId = owner;
            tenantId = tenant;
            retention = kept;
            if (anotherCallRunning) {
                return Reservation.IN_PROGRESS;
            }
            Held held = committed.get(key);
            if (held != null) {
                return Reservation.held(held);
            }
            open.put(key, new Held(fingerprint, null, null, traceId, null));
            return Reservation.TAKEN;
        }

        @Override
        public void complete(String owner, Key key, int status, String body) {
            Held taken = open.get(key);
            open.put(key, new Held(taken.fingerprint(), status, body, taken.traceId(), null));
        }

        @Override
        public void keepWriteResult(String owner, Key key, String result) {
            throw new AssertionError("a plugin's endpoint keeps its answer, not a contract's result");
        }

        @Override
        public Optional<Held> find(String owner, Key key) {
            throw new AssertionError("a plugin's endpoint takes its key in its unit of work");
        }
    }
}
