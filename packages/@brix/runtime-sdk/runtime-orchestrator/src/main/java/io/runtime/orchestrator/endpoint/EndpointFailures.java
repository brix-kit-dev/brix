/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.util.List;
import java.util.Map;

import io.runtime.sdk.capability.CommandSubmitException;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;
import io.runtime.sdk.error.PolicyAuditException;
import io.runtime.sdk.plugin.EndpointHandlingException;
import io.runtime.sdk.query.BrixQueryException;

/**
 * How a failed endpoint call is answered (root BRX-RS-MANIFEST-022, ERROR-010, ERROR-012). The controller writes the
 * answer; the dispatcher records the same status and code on the call's span and meters.
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
final class EndpointFailures {

    /** The code of every failure the caller is not told about. */
    static final String UNKNOWN = "platform.unknown";

    /** The safe parameter that says why a failure happened, a token from a fixed set (root BRX-RS-ERROR-013). */
    private static final String REASON = "reason";

    /** The query gateway's reason for a provider whose database was out of reach or whose lock was not free. */
    private static final String TRANSIENT = "transient";

    /** The policy audit writer's and the command outbox's reason for a database out of reach. */
    private static final String UNAVAILABLE = "unavailable";

    /** The policy audit writer's and the command outbox's reason for a statement or transaction out of time. */
    private static final String TIMEOUT = "timeout";

    private EndpointFailures() {
    }

    /**
     * Maps a failure.
     *
     * @param failure what the dispatcher or the handler threw
     * @return the answer
     */
    @SuppressWarnings("removal")
    static Failure of(Throwable failure) {
        if (failure instanceof EndpointAccessDeniedException denied) {
            // Root BRX-RS-MANIFEST-022, ERROR-019 item 3: the Dispatcher's own refusal, 401 or 403, with its own code.
            return new Failure(denied.status(), denied.errorCode(), denied.getMessage(), List.of(), denied.challenge(),
                false);
        }
        if (failure instanceof EndpointIdempotencyRefusedException refused) {
            // The Dispatcher's own refusal too (idempotency design D75), at its own status, not that of its category.
            return known(status(refused.code()), refused.code().wireCode());
        }
        if (failure instanceof EndpointHandlingException handling) {
            // Deprecated since 3.3.0, removed in 4.0.0 (standard-link plan queue item 39, D264): a handler written
            // before then may still choose its status, and is answered with it until the class is gone.
            return new Failure(handling.status(), handling.errorCode(), handling.getMessage(), List.of(), null, false);
        }
        if (failure instanceof BrixQueryException query && query.is(BrixQueryException.Code.PROVIDER_FAILED)) {
            if (TRANSIENT.equals(query.safeParameters().get(REASON))) {
                // The provider's database was out of reach, or a lock was not free in time, and the call may be tried
                // again: the gateway's code at 503, still never the cause (standard-link plan item 38, D229).
                return known(503, query.errorCode().wireCode());
            }
            // The provider's failure is its own (root BRX-RS-ERROR-010): the status of its category, never its code.
            // Every other query code answers like any expected failure, below (standard-link plan item 38, D225).
            return known(status(query.errorCode().category()), UNKNOWN);
        }
        if (failure instanceof EndpointRequestInvalidException invalid) {
            // Standard-link plan L7.2: the paths and rules the request breaks, never its values.
            return new Failure(400, EndpointRequestInvalidException.CODE, EndpointRequestInvalidException.CODE,
                invalid.violations(), null, false);
        }
        if (failure instanceof EndpointMediaTypeUnsupportedException) {
            // Standard-link plan queue item 10, Q10b, D132: the host writes the answer; the span and meters record it.
            return known(EndpointMediaTypeUnsupportedException.STATUS, EndpointMediaTypeUnsupportedException.ERROR_TYPE);
        }
        if (failure instanceof EndpointRequestTooLargeException) {
            return known(EndpointRequestTooLargeException.STATUS, EndpointRequestTooLargeException.CODE);
        }
        if (failure instanceof EndpointRequestTimeoutException) {
            return known(EndpointRequestTimeoutException.STATUS, EndpointRequestTimeoutException.CODE);
        }
        if (failure instanceof EndpointDeadlineExceededException) {
            return known(504, EndpointDeadlineExceededException.CODE);
        }
        if (failure instanceof EndpointRejectedException) {
            return known(503, EndpointRejectedException.CODE);
        }
        if (failure instanceof EndpointResponseInvalidException) {
            return known(500, UNKNOWN);
        }
        if (failure instanceof EndpointDispatchException) {
            return known(404, "endpoint.not_found");
        }
        if (failure instanceof BrixException brix && brix.errorCode() != null) {
            // Root BRX-RS-MANIFEST-022: an expected failure answers with its code, at the status of its category.
            return known(status(brix), brix.errorCode().wireCode());
        }
        // Root BRX-RS-MANIFEST-022, ERROR-012: anything else is platform.unknown, with the cause in the log only.
        return new Failure(500, UNKNOWN, UNKNOWN, List.of(), null, true);
    }

    /**
     * Returns the HTTP status of an expected failure: that of its category, unless it is a write of the platform's own
     * that recorded why it failed (standard-link plan queue item 38, D229). A policy audit record or a command's outbox
     * row the database was out of reach for answers 503, one that ran out of time 504, as the persistence codes do
     * (D220); any other reason keeps the 500 of the category. The code and its category stay as they are.
     *
     * @param failure the failure
     * @return the status
     */
    static int status(BrixException failure) {
        ErrorCode code = failure.errorCode();
        if (code == PolicyAuditException.Code.POLICY_USE_WRITE_FAILED
                || code == CommandSubmitException.Code.OUTBOX_APPEND_FAILED) {
            String reason = failure.safeParameters().get(REASON);
            if (UNAVAILABLE.equals(reason)) {
                return 503;
            }
            if (TIMEOUT.equals(reason)) {
                return 504;
            }
        }
        return status(code.category());
    }

    /**
     * Returns the status of an idempotency refusal, the Dispatcher's own (idempotency design D75; root
     * BRX-RS-ERROR-019 item 3): a call without a usable key 400, one while another with the key runs 409, and one with
     * other content than the call that holds the key 422.
     *
     * @param code the refusal
     * @return the status
     */
    static int status(EndpointIdempotencyRefusedException.Code code) {
        return switch (code) {
            case KEY_REQUIRED -> 400;
            case IN_PROGRESS -> 409;
            case CONFLICT -> 422;
        };
    }

    /**
     * Returns the HTTP status of an error category.
     *
     * @param category the category
     * @return the status
     */
    static int status(ErrorCategory category) {
        return switch (category) {
            case INVALID -> 400;
            case DENIED -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT, ABORTED -> 409;
            case UNAVAILABLE -> 503;
            case DEADLINE_EXCEEDED -> 504;
            case INTERNAL -> 500;
        };
    }

    /**
     * Returns the meter outcome of an answer.
     *
     * @param status the HTTP status
     * @param code the error's wire code, or {@code null} on success
     * @return one of the outcomes of {@link EndpointMetrics#finished}
     */
    static String outcome(int status, String code) {
        if (code == null) {
            return "ok";
        }
        return switch (status) {
            case 401, 403 ->
                EndpointAccessDeniedException.STEP_UP_REQUIRED.equals(code) ? "step_up_required" : "denied";
            case 404 -> "not_found";
            case 409 -> "conflict";
            case 503 -> EndpointRejectedException.CODE.equals(code) ? "rejected" : "unavailable";
            case 504 -> "deadline_exceeded";
            default -> status < 500 ? "invalid" : "failed";
        };
    }

    private static Failure known(int status, String code) {
        return new Failure(status, code, code, List.of(), null, false);
    }

    /**
     * The answer to a failed call.
     *
     * @param status the HTTP status
     * @param code the wire code
     * @param message the message of the error envelope
     * @param violations the request's schema violations, for {@code endpoint.invalid_request}
     * @param challenge the {@code WWW-Authenticate} header of {@code auth.step_up_required}, otherwise {@code null}
     * @param unexpected whether the cause belongs in the log
     */
    record Failure(int status, String code, String message, List<Map<String, String>> violations, String challenge,
            boolean unexpected) {
    }
}
