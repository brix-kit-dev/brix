/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.EnumMap;
import java.util.EnumSet;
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
        // A refusal is a defect of the publishing plugin, which the end caller cannot fix, unless the time was up.
        assertEquals(EventPublishException.Code.class,
            EventPublishException.Code.class.getMethod("category").getDeclaringClass(), "Code declares category()");
        Map<EventPublishException.Code, String> wireCodes = new EnumMap<>(EventPublishException.Code.class);
        wireCodes.put(EventPublishException.Code.INVALID_EVENT, "event.invalid");
        wireCodes.put(EventPublishException.Code.UNDECLARED_EVENT, "event.undeclared");
        wireCodes.put(EventPublishException.Code.NO_ACTIVE_TRANSACTION, "event.no_active_transaction");
        wireCodes.put(EventPublishException.Code.TENANT_UNREACHED, "event.tenant_unreached");
        wireCodes.put(EventPublishException.Code.PAYLOAD_INVALID, "event.payload_invalid");
        wireCodes.put(EventPublishException.Code.PAYLOAD_TOO_LARGE, "event.payload_too_large");
        wireCodes.put(EventPublishException.Code.DEADLINE_EXCEEDED, "event.deadline_exceeded");
        assertEquals(EnumSet.allOf(EventPublishException.Code.class), EnumSet.copyOf(wireCodes.keySet()),
            "every code is in the table");
        for (EventPublishException.Code code : EventPublishException.Code.values()) {
            assertEquals(wireCodes.get(code), code.wireCode(), code.name());
            assertEquals(code == EventPublishException.Code.DEADLINE_EXCEEDED ? ErrorCategory.DEADLINE_EXCEEDED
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
        assertEquals(1, EventPublishException.class.getConstructors().length, "none that takes a text (ERROR-013)");
    }
}
