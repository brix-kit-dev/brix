/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.InvocationScope;
import io.runtime.sdk.plugin.TraceContext;

/** The trace of a message's envelope (root BRX-RS-MESSAGE-021, OTEL-002; convergence list point 45t-4). */
class MessageTraceTest {

    static final TraceContext CALL =
        new TraceContext("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "brix=1");

    @AfterEach
    void clear() {
        MDC.clear();
    }

    /** Runs the work in a call the runtime admitted, whose trace is {@link #CALL}. */
    static <T> T inACall(Supplier<T> work) {
        return inACall(CALL, work);
    }

    private static <T> T inACall(TraceContext trace, Supplier<T> work) {
        return RuntimeInvocations.within(new RuntimeInvocation(CallerIdentity.service("test-owner"),
            RuntimeInvocation.Kind.EVENT, Set.of(), InvocationScope.platform(), AccessDecision.none(),
            Optional.of(trace), Instant.now().plusSeconds(60), CancellationSignal.none(), 0), work);
    }

    @Test
    void theCallsTraceIsTheMessages() {
        assertEquals(CALL, inACall(MessageTrace::current));
        TraceContext stateless = new TraceContext(CALL.traceparent(), null);
        assertEquals(stateless, inACall(stateless, MessageTrace::current));
    }

    @Test
    void aTracestateTheOutboxCannotTakeIsLeftOut() {
        // Its column holds 512 characters, and PostgreSQL no NUL; the handler's own message must not fail for it.
        TraceContext longest = new TraceContext(CALL.traceparent(), "x".repeat(512));
        assertEquals(longest, inACall(longest, MessageTrace::current));
        for (String state : List.of("x".repeat(513), "brix=\0", "brix=\u00e9", "")) {
            TraceContext sent = inACall(new TraceContext(CALL.traceparent(), state), MessageTrace::current);
            assertEquals(new TraceContext(CALL.traceparent(), null), sent);
        }
    }

    @Test
    void outsideACallTheMessageStartsATraceWhateverTheLoggingContextHolds() {
        // A host's filter, or a plugin, may put what a caller's header said there (OTEL-002: no untrusted parent).
        MDC.put("traceparent", CALL.traceparent());
        MDC.put("traceId", CALL.traceparent().substring(3, 35));

        TraceContext first = MessageTrace.current();
        TraceContext second = MessageTrace.current();

        assertTrue(first.traceparent().matches("00-[0-9a-f]{32}-[0-9a-f]{16}-01"), first.traceparent());
        assertNotEquals(traceId(CALL), traceId(first));
        assertNotEquals(traceId(first), traceId(second));
        assertNull(first.tracestate());
    }

    private static String traceId(TraceContext trace) {
        return trace.traceparent().substring(3, 35);
    }
}
