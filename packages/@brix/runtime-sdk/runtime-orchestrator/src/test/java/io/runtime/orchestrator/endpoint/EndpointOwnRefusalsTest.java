/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.plugin.EndpointHandlingException;

/**
 * The Dispatcher's own refusals answer at their own statuses with their own lowercase {@code endpoint.} codes (root
 * BRX-RS-MANIFEST-022, ERROR-012, ERROR-019 item 3) and no longer go through the deprecated
 * {@code EndpointHandlingException}, which a handler written before 3.3.0 may still throw until 4.0.0 (standard-link
 * plan queue item 39, 39b, D264).
 */
class EndpointOwnRefusalsTest {

    @Test
    void theAccessRefusalsHaveLowercaseEndpointCodes() {
        assertEquals("endpoint.authentication_required", EndpointAccessDeniedException.AUTHENTICATION_REQUIRED);
        assertEquals("endpoint.token_not_accepted", EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED);
        assertEquals("endpoint.tenant_context_forbidden", EndpointAccessDeniedException.TENANT_CONTEXT_FORBIDDEN);
        assertEquals("endpoint.tenant_context_required", EndpointAccessDeniedException.TENANT_CONTEXT_REQUIRED);
        assertEquals("endpoint.permission_denied", EndpointAccessDeniedException.PERMISSION_DENIED);
        // The one of root BRX-RS-SECURITY-015, which the console answers by asking for the passkey.
        assertEquals("auth.step_up_required", EndpointAccessDeniedException.STEP_UP_REQUIRED);
    }

    @Test
    @SuppressWarnings("removal")
    void anAccessRefusalIsTheDispatchersOwn() {
        assertFalse(EndpointHandlingException.class.isAssignableFrom(EndpointAccessDeniedException.class));
        assertFalse(BrixException.class.isAssignableFrom(EndpointAccessDeniedException.class));
    }

    @Test
    void anAccessRefusalIsAnsweredWithItsStatusCodeAndMessage() {
        EndpointFailures.Failure unauthenticated = EndpointFailures.of(new EndpointAccessDeniedException(401,
            EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, "demo.read.v1", "Authentication is required"));
        EndpointFailures.Failure forbidden = EndpointFailures.of(new EndpointAccessDeniedException(403,
            EndpointAccessDeniedException.PERMISSION_DENIED, "demo.read.v1", "Permission denied"));

        assertEquals(new EndpointFailures.Failure(401, "endpoint.authentication_required", "Authentication is required",
            List.of(), null, false), unauthenticated);
        assertEquals(new EndpointFailures.Failure(403, "endpoint.permission_denied", "Permission denied", List.of(),
            null, false), forbidden);
        assertEquals("denied", EndpointFailures.outcome(unauthenticated.status(), unauthenticated.code()));
        assertEquals("denied", EndpointFailures.outcome(forbidden.status(), forbidden.code()));
        // Part of the usual way of an administrator, so it is not counted with those who may not.
        assertEquals("step_up_required", EndpointFailures.outcome(401, EndpointAccessDeniedException.STEP_UP_REQUIRED));
    }

    @Test
    void anAccessRefusalAnswersOnly401Or403WithAnEndpointCode() {
        assertThrows(IllegalArgumentException.class, () -> new EndpointAccessDeniedException(400,
            EndpointAccessDeniedException.PERMISSION_DENIED, "demo.read.v1", "Permission denied"));
        assertThrows(IllegalArgumentException.class, () -> new EndpointAccessDeniedException(500,
            EndpointAccessDeniedException.PERMISSION_DENIED, "demo.read.v1", "Permission denied"));
        assertThrows(IllegalArgumentException.class, () -> new EndpointAccessDeniedException(403,
            "ENDPOINT_PERMISSION_DENIED", "demo.read.v1", "Permission denied"));
    }

    @Test
    void theIdempotencyRefusalsKeepTheirCodesAndDeclareTheirCategories() {
        Map<EndpointIdempotencyRefusedException.Code, String> codes = Map.of(
            EndpointIdempotencyRefusedException.Code.KEY_REQUIRED, "endpoint.idempotency_key_required",
            EndpointIdempotencyRefusedException.Code.IN_PROGRESS, "endpoint.idempotency_in_progress",
            EndpointIdempotencyRefusedException.Code.CONFLICT, "endpoint.idempotency_conflict");
        Map<EndpointIdempotencyRefusedException.Code, ErrorCategory> categories = Map.of(
            EndpointIdempotencyRefusedException.Code.KEY_REQUIRED, ErrorCategory.INVALID,
            EndpointIdempotencyRefusedException.Code.IN_PROGRESS, ErrorCategory.ABORTED,
            EndpointIdempotencyRefusedException.Code.CONFLICT, ErrorCategory.CONFLICT);

        assertEquals(3, EndpointIdempotencyRefusedException.Code.values().length);
        for (EndpointIdempotencyRefusedException.Code code : EndpointIdempotencyRefusedException.Code.values()) {
            assertEquals(codes.get(code), code.wireCode());
            assertEquals(categories.get(code), code.category());
        }
    }

    @Test
    @SuppressWarnings("removal")
    void anIdempotencyRefusalIsABrixExceptionAnsweredAtTheDispatchersOwnStatus() {
        Map<EndpointIdempotencyRefusedException.Code, Integer> statuses = Map.of(
            EndpointIdempotencyRefusedException.Code.KEY_REQUIRED, 400,
            EndpointIdempotencyRefusedException.Code.IN_PROGRESS, 409,
            EndpointIdempotencyRefusedException.Code.CONFLICT, 422);

        assertTrue(BrixException.class.isAssignableFrom(EndpointIdempotencyRefusedException.class));
        assertFalse(EndpointHandlingException.class.isAssignableFrom(EndpointIdempotencyRefusedException.class));
        statuses.forEach((code, status) -> {
            EndpointIdempotencyRefusedException refused = new EndpointIdempotencyRefusedException(code);

            assertEquals(code, refused.errorCode());
            assertEquals(code.wireCode(), refused.getMessage());
            assertEquals(new EndpointFailures.Failure(status, code.wireCode(), code.wireCode(), List.of(), null, false),
                EndpointFailures.of(refused));
        });
    }

    @Test
    @SuppressWarnings("removal")
    void aHandlerThatStillThrowsTheDeprecatedExceptionIsAnsweredWithItsStatusUntilItIsRemoved() {
        EndpointFailures.Failure answer = EndpointFailures.of(
            new EndpointHandlingException(409, "orders.taken", "The order is taken"));

        assertEquals(new EndpointFailures.Failure(409, "orders.taken", "The order is taken", List.of(), null, false),
            answer);
    }
}
