/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.capability.NotificationException.Code;
import io.runtime.sdk.error.ErrorCategory;

class NotificationCapabilityContractTest {

    @Test
    void everyNotificationCodeDeclaresItsCategory() throws NoSuchMethodException {
        // Standard-link plan queue item 38, D225-D227: a request or template the plugin got wrong is its defect, which
        // the end caller cannot fix (D226); a message the channel did not take, refused, failed or timed out under the
        // one code of root BRX-RS-ERROR-017, is answered like a failed external call (D227).
        assertEquals(Code.class, Code.class.getMethod("category").getDeclaringClass(), "Code declares category()");
        Map<Code, ErrorCategory> expected = new EnumMap<>(Code.class);
        expected.put(Code.DELIVERY_FAILED, ErrorCategory.UNAVAILABLE);
        expected.put(Code.DELIVERY_UNAVAILABLE, ErrorCategory.UNAVAILABLE);
        expected.put(Code.REQUEST_INVALID, ErrorCategory.INTERNAL);
        expected.put(Code.TEMPLATE_NOT_FOUND, ErrorCategory.INTERNAL);
        expected.put(Code.TEMPLATE_INVALID, ErrorCategory.INTERNAL);
        assertEquals(EnumSet.allOf(Code.class), EnumSet.copyOf(expected.keySet()), "every code is in the table");
        for (Code code : Code.values()) {
            assertEquals(expected.get(code), code.category(), code.name());
        }
    }
}
