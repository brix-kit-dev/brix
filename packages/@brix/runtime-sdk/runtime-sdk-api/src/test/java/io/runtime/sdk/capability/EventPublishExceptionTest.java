/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;

/**
 * A refused event is a stable {@link BrixException} with a code of its own (root BRX-RS-ERROR-007, ERROR-013;
 * standard-link plan queue item 37, D241).
 */
class EventPublishExceptionTest {

    @Test
    void everyCodeHasItsWireCodeAndDeclaresItsCategory() throws NoSuchMethodException {
        // Every refusal is a defect of the publishing plugin, which the end caller cannot fix; only the code of the
        // direct bus's broker that did not take an event, which no bus raises since 3.3.0, is unavailable.
        assertEquals(EventPublishException.Code.class,
            EventPublishException.Code.class.getMethod("category").getDeclaringClass(), "Code declares category()");
        Map<EventPublishException.Code, String> wireCodes = new EnumMap<>(EventPublishException.Code.class);
        wireCodes.put(EventPublishException.Code.INVALID_EVENT, "event.invalid");
        wireCodes.put(EventPublishException.Code.UNDECLARED_EVENT, "event.undeclared");
        wireCodes.put(EventPublishException.Code.NO_ACTIVE_TRANSACTION, "event.no_active_transaction");
        wireCodes.put(EventPublishException.Code.TENANT_UNREACHED, "event.tenant_unreached");
        wireCodes.put(EventPublishException.Code.PAYLOAD_INVALID, "event.payload_invalid");
        wireCodes.put(EventPublishException.Code.PAYLOAD_TOO_LARGE, "event.payload_too_large");
        wireCodes.put(EventPublishException.Code.SEND_FAILED, "event.send_failed");
        wireCodes.put(EventPublishException.Code.PUBLISH_FAILED, "event.publish_failed");
        assertEquals(EnumSet.allOf(EventPublishException.Code.class), EnumSet.copyOf(wireCodes.keySet()),
            "every code is in the table");
        for (EventPublishException.Code code : EventPublishException.Code.values()) {
            assertEquals(wireCodes.get(code), code.wireCode(), code.name());
            assertEquals(code == EventPublishException.Code.SEND_FAILED ? ErrorCategory.UNAVAILABLE
                : ErrorCategory.INTERNAL, code.category(), code.name());
        }
    }

    @Test
    void aRefusalCarriesItsCodeTheEventTypeAndTheCauseOnly() {
        IllegalStateException cause = new IllegalStateException("internal detail");

        EventPublishException refused = new EventPublishException(EventPublishException.Code.UNDECLARED_EVENT,
            Map.of("eventType", "SampleOrderPlaced"), cause);

        assertInstanceOf(BrixException.class, refused);
        assertSame(EventPublishException.Code.UNDECLARED_EVENT, refused.errorCode());
        assertEquals("event.undeclared", refused.getMessage(), "the code, never a text");
        assertEquals(Map.of("eventType", "SampleOrderPlaced"), refused.safeParameters());
        assertSame(cause, refused.getCause());
        assertNull(deprecatedEventId(refused), "the caller holds the event; the bus logs its id");
    }

    @Test
    @SuppressWarnings("removal")
    void theDeprecatedConstructorsKeepNoTextAndSayEventPublishFailed() {
        // Kept until 4.0.0 for code written against them; no bus of the platform uses them.
        IllegalStateException cause = new IllegalStateException("cause");
        List<EventPublishException> deprecated = List.of(
            new EventPublishException("tenant 42 is not allowed"),
            new EventPublishException("tenant 42 is not allowed", cause),
            new EventPublishException("event-7", "tenant 42 is not allowed", cause));

        for (EventPublishException exception : deprecated) {
            assertSame(EventPublishException.Code.PUBLISH_FAILED, exception.errorCode());
            assertEquals("event.publish_failed", exception.getMessage());
            assertFalse(String.valueOf(exception).contains("tenant 42"), "the text is not kept (ERROR-013)");
            assertEquals(Map.of(), exception.safeParameters());
        }
        assertNull(deprecated.get(0).getCause());
        assertSame(cause, deprecated.get(1).getCause());
        assertSame(cause, deprecated.get(2).getCause());
        assertNull(deprecated.get(1).getEventId());
        assertEquals("event-7", deprecated.get(2).getEventId());
    }

    @SuppressWarnings("removal")
    private static String deprecatedEventId(EventPublishException exception) {
        return exception.getEventId();
    }
}
