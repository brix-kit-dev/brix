/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.command.CommandEnvelope;
import io.runtime.sdk.event.EventScope;

/**
 * The contexts a handler gets (root BRX-RS-MANIFEST-028): the runtime makes each in one way, whole, and an endpoint's
 * holds nothing of the call as it was sent (convergence list point 45u-6).
 */
class InvocationContractTest {

    private static final TraceContext TRACE =
        new TraceContext("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01", null);

    @Test
    void eachIsMadeInOneWay() {
        for (Class<?> made : List.of(EndpointInvocation.class, QueryInvocation.class, CommandInvocation.class,
                EventInvocation.class, TaskInvocation.class, AccessDecision.class, PublisherDecision.class)) {
            assertEquals(1, made.getConstructors().length, made.getSimpleName());
        }
    }

    @Test
    void anEndpointsHoldsItsRequestAndWhatTheRuntimeVerified() {
        assertEquals(List.of("body", "caller", "scope", "access", "trace", "deadline", "cancellation", "idempotency",
                "allowedActions", "callerAddress"),
            Arrays.stream(EndpointInvocation.class.getRecordComponents()).map(RecordComponent::getName).toList());
    }

    @Test
    void anEndpointAndAQueryNameWhatTheyShareAlike() {
        // Root §5.4, BRX-RS-MANIFEST-021 and MANIFEST-028: a plugin reads its caller, tenant and trace in one way.
        Map<String, Class<?>> query = new LinkedHashMap<>();
        for (RecordComponent part : QueryInvocation.class.getRecordComponents()) {
            query.put(part.getName(), part.getType());
        }
        query.remove("request");
        Map<String, Class<?>> endpoint = new LinkedHashMap<>();
        for (RecordComponent part : EndpointInvocation.class.getRecordComponents()) {
            endpoint.put(part.getName(), part.getType());
        }
        endpoint.keySet().retainAll(query.keySet());

        assertEquals(query, endpoint);
    }

    @Test
    void whatTheRuntimeLeavesOutIsNotMadeUp() {
        CommandEnvelope<String> command = new CommandEnvelope<>("c-1", "sample-orders.cancel-order", "1.0.0",
            Instant.EPOCH, "sample-shipping", EventScope.PLATFORM, null, "c-1", null, TRACE.traceparent(), null, "o-7",
            "order", "o-7", "o-7", null);
        IdempotencyContext key = new IdempotencyContext("sample-orders.cancel-order", "o-7");

        assertThrows(NullPointerException.class, () -> new CommandInvocation<>(command, null, TRACE, Instant.EPOCH,
            CancellationSignal.none(), key, 1), "access");
        assertThrows(NullPointerException.class, () -> new CommandInvocation<>(command, AccessDecision.none(), TRACE,
            Instant.EPOCH, CancellationSignal.none(), null, 1), "idempotency");
        assertThrows(NullPointerException.class, () -> new TaskInvocation("sample.heartbeat", "t", Instant.EPOCH,
            ExecutionIdentity.service("sample"), InvocationScope.platform(), null, TRACE, Instant.EPOCH,
            CancellationSignal.none(), key, 1), "access");
        assertThrows(NullPointerException.class,
            () -> new AccessDecision(Set.of(), Map.of(), null, Optional.empty(), Map.of()), "tenantRoleType");
        assertThrows(NullPointerException.class,
            () -> new AccessDecision(Set.of(), Map.of(), Optional.empty(), null, Map.of()), "tenantRefId");
        assertThrows(NullPointerException.class,
            () -> new AccessDecision(Set.of(), Map.of(), Optional.empty(), Optional.empty(), null),
            "effectivePermissions");
    }
}
