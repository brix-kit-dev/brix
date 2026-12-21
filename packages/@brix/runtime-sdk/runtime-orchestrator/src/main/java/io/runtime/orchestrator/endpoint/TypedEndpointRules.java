/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.util.Map;
import java.util.Optional;

import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * What an endpoint needs in order to start, the same for a plugin's and an operational module's (root
 * BRX-RS-HOST-014, MANIFEST-017, MANIFEST-018; idempotency design D78).
 *
 * <ul>
 *   <li>Its handler is a {@link TypedEndpointHandler}: the runtime checks every request and response of it against
 *   the endpoint's schemas (standard-link plan L7.2). A handler of another shape is refused (convergence list point
 *   45k-2a), and so is one whose class names no request type, such as a lambda: the runtime reads the request into
 *   the type the class names (convergence list point 45k-2b-3).</li>
 *   <li>Its request and response schemas are on the class path, with every schema they refer to, the response schema
 *   of an endpoint that answers {@code 204} too: an answer without a body still names its schema (MANIFEST-017). The
 *   runtime then checks every request and answer, and never meets a schema that is not there (convergence list point
 *   45k-2b-1).</li>
 *   <li>An endpoint whose results are replayed declares no secret or credential in its response: the runtime keeps
 *   the answer (idempotency design §4.6, D74).</li>
 * </ul>
 */
public final class TypedEndpointRules {

    private TypedEndpointRules() {
    }

    /**
     * Finds what keeps an endpoint from starting.
     *
     * @param handler its handler
     * @param contract its contract
     * @param classes the class path of its schemas
     * @return what is wrong, as the rest of a sentence that begins with the endpoint's name
     */
    public static Optional<String> problem(Object handler, EndpointContract contract, ClassLoader classes) {
        if (!(handler instanceof TypedEndpointHandler<?, ?>)) {
            return Optional.of(handler == null ? "has no handler"
                : "has a handler that is not a TypedEndpointHandler (" + handler.getClass().getName() + "); the "
                    + "runtime checks every request and response against the endpoint's schemas, so it starts only "
                    + "typed handlers");
        }
        if (TypedEndpoints.requestType(handler.getClass()).isEmpty()) {
            return Optional.of(TypedEndpoints.namesNoRequestType(handler));
        }
        Optional<String> request = missing("request", contract.requestSchemaRef(), classes);
        if (request.isPresent()) {
            return request;
        }
        Optional<String> response = missing("response", contract.responseSchemaRef(), classes);
        if (response.isPresent() || contract.replay() == null || contract.status() == 204) {
            return response;
        }
        return ReplayableAnswers.fieldNotKept(contract.responseSchemaRef(), classes)
            .map(field -> "has its results replayed, and its response declares a secret or credential at " + field
                + "; the runtime does not keep those");
    }

    private static Optional<String> missing(String kind, String schemaRef, ClassLoader classes) {
        return EndpointSchemaFiles.withReferred(schemaRef, classes).entrySet().stream()
            .filter(schema -> schema.getValue().isEmpty())
            .map(Map.Entry::getKey)
            .findFirst()
            .map(absent -> "names the " + kind + " schema '" + schemaRef + "', which "
                + (absent.equals(schemaRef) ? "" : "refers to '" + absent + "', which ") + "is not on its class path");
    }
}
