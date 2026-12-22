/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/**
 * What an event says about itself (root BRX-RS-MESSAGE-021; convergence list point 45t-3): what the runtime reads, and
 * nothing it does not.
 */
class IntegrationEventContractTest {

    @Test
    void anEventSaysNothingTheRuntimeDoesNotRead() {
        Set<String> members = Arrays.stream(IntegrationEvent.class.getDeclaredMethods())
            .filter(method -> Modifier.isPublic(method.getModifiers()))
            .map(method -> method.getName()).collect(Collectors.toSet());

        assertEquals(Set.of("eventTypeId", "getRoutingKey", "payload", "scope", "getTenantId", "getEventId",
            "getTimestamp", "getCorrelationId", "withCorrelationId", "getCausationId", "withCausationId", "getTraceId",
            "setTraceId", "withTraceId", "toString"), members);
    }

    @Test
    void anEventIsMadeForATenantByItsNumberOrForThePlatformInSoManyWords() {
        Set<List<Class<?>>> made = Arrays.stream(IntegrationEvent.class.getDeclaredConstructors())
            .map(constructor -> List.of(constructor.getParameterTypes())).collect(Collectors.toSet());

        assertEquals(Set.of(List.of(long.class), List.of(EventScope.class)), made);
    }

    @Test
    void anEventsTenantIsNotItsClassesToChange() throws NoSuchMethodException {
        for (String member : List.of("scope", "getTenantId")) {
            assertTrue(Modifier.isFinal(IntegrationEvent.class.getMethod(member).getModifiers()), member);
        }
    }
}
