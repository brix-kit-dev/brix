/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.admin.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;

/**
 * platform-admin's own failures (standard-link queue item 39, 39d, D263): each code declares its category, so the
 * runtime answers with the category's status, the status the old code had: {@code PLATFORM_AUDIT_QUERY_INVALID} and
 * {@code PLATFORM_BOOTSTRAP_INVALID_REQUEST} 400 and {@code PLATFORM_AUDIT_WRITE_FAILED} 503. What the bootstrap owner
 * refuses is its own code since contract 3.0.0, so {@code platform-admin.bootstrap_not_ready} is gone and
 * {@code platform-admin.bootstrap_request_invalid} is left for a body that is no JSON object (39g, D269).
 * {@code platform-admin.setup_link_invalid} answers what used to be {@code platform.unknown}, 500 (D289).
 */
class PlatformAdminEndpointExceptionTest {

    @Test
    void eachCodeDeclaresItsCategory() {
        Map<String, ErrorCategory> expected = new LinkedHashMap<>();
        expected.put("platform-admin.audit_query_invalid", ErrorCategory.INVALID);
        expected.put("platform-admin.audit_write_failed", ErrorCategory.UNAVAILABLE);
        expected.put("platform-admin.bootstrap_request_invalid", ErrorCategory.INVALID);
        expected.put("platform-admin.setup_link_invalid", ErrorCategory.INVALID);

        Map<String, ErrorCategory> declared = Arrays.stream(PlatformAdminEndpointException.Code.values())
            .collect(Collectors.toMap(PlatformAdminEndpointException.Code::wireCode,
                PlatformAdminEndpointException.Code::category, (first, second) -> first, LinkedHashMap::new));

        assertEquals(expected, declared);
    }

    @Test
    void eachCodeIsTheModuleWithItsReasonInLowerCase() {
        // D263: {module id}.{reason}, the reason without the module's prefix; the constant is the reason.
        for (PlatformAdminEndpointException.Code code : PlatformAdminEndpointException.Code.values()) {
            assertEquals("platform-admin." + code.name().toLowerCase(Locale.ROOT), code.wireCode(), code.name());
            assertTrue(code.wireCode().matches("[a-z][a-z0-9_.-]{0,63}"), "the audit keeps " + code.wireCode());
        }
    }

    @Test
    void itCarriesOnlyItsCodeAndItsCause() {
        // Root BRX-RS-ERROR-013: no message of its own; the cause stays for the log and is never answered.
        IllegalStateException cause = new IllegalStateException("the platform audit is down");
        PlatformAdminEndpointException failure = new PlatformAdminEndpointException(
            PlatformAdminEndpointException.Code.AUDIT_WRITE_FAILED, cause);

        assertTrue(failure instanceof BrixException);
        assertSame(PlatformAdminEndpointException.Code.AUDIT_WRITE_FAILED, failure.code());
        assertSame(failure.code(), failure.errorCode());
        assertEquals("platform-admin.audit_write_failed", failure.getMessage());
        assertEquals(Map.of(), failure.safeParameters());
        assertSame(cause, failure.getCause());

        assertNull(new PlatformAdminEndpointException(PlatformAdminEndpointException.Code.AUDIT_QUERY_INVALID)
            .getCause());
    }
}
