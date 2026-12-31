/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.runtime.orchestrator.endpoint;

import java.time.Duration;

/**
 * Raised by the Runtime Shell Dispatcher when an invocation fails the declared
 * endpoint access policy. It is always thrown before the endpoint handler runs.
 *
 * <p>The refusal is the Dispatcher's own (root BRX-RS-MANIFEST-022): it answers 401 when the call has no verified
 * caller, or one who has to confirm first who they are, and 403 otherwise, with its own code, not by an error category
 * (root BRX-RS-ERROR-019 item 3). Since 3.3.0 the codes are lowercase, as root BRX-RS-ERROR-012 writes them, and the refusal no longer
 * extends the deprecated {@code EndpointHandlingException} (standard-link plan queue item 39, 39b, D264); until then
 * they were {@code ENDPOINT_AUTHENTICATION_REQUIRED}, {@code ENDPOINT_TOKEN_NOT_ACCEPTED},
 * {@code ENDPOINT_TENANT_CONTEXT_FORBIDDEN}, {@code ENDPOINT_TENANT_CONTEXT_REQUIRED} and
 * {@code ENDPOINT_PERMISSION_DENIED}.</p>
 *
 * @author Runtime SDK Team
 * @since 3.2.0
 */
public final class EndpointAccessDeniedException extends RuntimeException {

    /** No Runtime-verified principal for an endpoint that requires one. */
    public static final String AUTHENTICATION_REQUIRED = "endpoint.authentication_required";
    /** The verified token class is not accepted by the endpoint, or its tenant is not a tenant's number. */
    public static final String TOKEN_NOT_ACCEPTED = "endpoint.token_not_accepted";
    /** The endpoint forbids a tenant context but the principal carries one. */
    public static final String TENANT_CONTEXT_FORBIDDEN = "endpoint.tenant_context_forbidden";
    /** The endpoint requires a tenant context but the principal carries none. */
    public static final String TENANT_CONTEXT_REQUIRED = "endpoint.tenant_context_required";
    /** The verified principal lacks the declared permissions. */
    public static final String PERMISSION_DENIED = "endpoint.permission_denied";
    /** The caller proved who they are too long ago, or less strongly than the endpoint asks (root BRX-RS-SECURITY-015). */
    public static final String STEP_UP_REQUIRED = "auth.step_up_required";

    private static final long serialVersionUID = 1L;

    private final int status;
    private final String errorCode;
    private final String endpointId;
    private final String challenge;

    /**
     * Creates an access denial.
     *
     * @param status protocol status code, 401 or 403
     * @param errorCode one of the {@code endpoint.} codes of this class
     * @param endpointId denied endpoint id
     * @param message safe error message
     */
    public EndpointAccessDeniedException(int status, String errorCode, String endpointId, String message) {
        this(status, errorCode, endpointId, message, null);
        if (status != 401 && status != 403) {
            throw new IllegalArgumentException("An access refusal answers 401 or 403");
        }
        if (errorCode == null || !errorCode.startsWith("endpoint.")) {
            throw new IllegalArgumentException("An access refusal has an endpoint. code");
        }
    }

    private EndpointAccessDeniedException(int status, String errorCode, String endpointId, String message,
            String challenge) {
        super(message, null, false, false);
        this.status = status;
        this.errorCode = errorCode;
        this.endpointId = endpointId;
        this.challenge = challenge;
    }

    /**
     * Refuses a caller who has to confirm first who they are, and says what is asked of them as RFC 9470 does.
     *
     * @param endpointId denied endpoint id
     * @param acr how strongly
     * @param maxAge how long ago at most
     * @return the refusal
     */
    static EndpointAccessDeniedException stepUpRequired(String endpointId, String acr, Duration maxAge) {
        return new EndpointAccessDeniedException(401, STEP_UP_REQUIRED, endpointId,
            "A recent confirmation of who you are is required",
            "Bearer error=\"insufficient_user_authentication\", acr_values=\"" + acr + "\", max_age=\""
                + maxAge.toSeconds() + "\"");
    }

    /**
     * Returns the protocol status code.
     *
     * @return 401 or 403
     */
    public int status() {
        return status;
    }

    /**
     * Returns the stable error code.
     *
     * @return one of the codes of this class
     */
    public String errorCode() {
        return errorCode;
    }

    /**
     * Returns what is asked of the caller, for the answer's {@code WWW-Authenticate} header.
     *
     * @return the challenge, or {@code null} for a refusal that nothing the caller proves would change
     */
    String challenge() {
        return challenge;
    }

    /**
     * Returns the denied endpoint id.
     *
     * @return endpoint id
     */
    public String endpointId() {
        return endpointId;
    }
}
