/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/**
 * What an event says about itself (root BRX-RS-MESSAGE-021; convergence list points 45t-3 and 45t-4): its type, its
 * key, its payload and whose it is. The runtime builds the rest of the envelope.
 */
class IntegrationEventContractTest {

    static final class Fact extends IntegrationEvent {
        Fact(long tenantId) {
            super(tenantId);
        }

        Fact(EventScope scope) {
            super(scope);
        }

        @Override
        public String eventTypeId() {
            return "Fact";
        }

        @Override
        public String getRoutingKey() {
            return "fact.1";
        }

        @Override
        public Object payload() {
            return List.of();
        }
    }

    @Test
    void anEventSaysNothingTheRuntimeDoesNotRead() {
        Set<String> members = Arrays.stream(IntegrationEvent.class.getDeclaredMethods())
            .filter(method -> Modifier.isPublic(method.getModifiers()))
            .map(method -> method.getName()).collect(Collectors.toSet());

        assertEquals(Set.of("eventTypeId", "getRoutingKey", "payload", "scope", "getTenantId", "getEventId",
            "getTimestamp", "toString"), members);
    }

    @Test
    void anEventsClassGivesItsTypeItsKeyAndItsPayload() throws NoSuchMethodException {
        for (String member : List.of("eventTypeId", "getRoutingKey", "payload")) {
            assertTrue(Modifier.isAbstract(IntegrationEvent.class.getMethod(member).getModifiers()), member);
        }
    }

    @Test
    void anEventsIdTimeAndTenantAreNotItsClassesToChange() throws NoSuchMethodException {
        for (String member : List.of("getEventId", "getTimestamp", "scope", "getTenantId")) {
            assertTrue(Modifier.isFinal(IntegrationEvent.class.getMethod(member).getModifiers()), member);
        }
    }

    @Test
    void anEventIsMadeForATenantByItsNumberOrForThePlatformInSoManyWords() {
        Set<List<Class<?>>> made = Arrays.stream(IntegrationEvent.class.getDeclaredConstructors())
            .map(constructor -> List.of(constructor.getParameterTypes())).collect(Collectors.toSet());

        assertEquals(Set.of(List.of(long.class), List.of(EventScope.class)), made);
        assertEquals(EventScope.TENANT, new Fact(910001L).scope());
        assertEquals("910001", new Fact(910001L).getTenantId());
        assertEquals(EventScope.PLATFORM, new Fact(EventScope.PLATFORM).scope());
        assertNull(new Fact(EventScope.PLATFORM).getTenantId());
        assertThrows(IllegalArgumentException.class, () -> new Fact(EventScope.TENANT), "a TENANT event has a tenant");
        assertThrows(IllegalArgumentException.class, () -> new Fact(null));
    }
}
