/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;

/**
 * What an endpoint's manifest says about its request, its response, its deadline and the replay of its results (root
 * BRX-RS-MANIFEST-017, MANIFEST-018, MANIFEST-022; standard-link plan L7.2, L7.3, L7.5, point 10a).
 *
 * <p>An endpoint names both its schemas: one that takes no input names an empty request schema, and one that answers
 * without a body an empty response schema (MANIFEST-017). The runtime checks every request and every answer against
 * them (convergence list point 45k-2b-1).</p>
 *
 * @param requestSchemaRef the request's {@code brix://schemas/...} reference
 * @param responseSchemaRef the response's {@code brix://schemas/...} reference
 * @param status the status a success answers with: 200, 201, 202 or 204
 * @param timeoutPolicyRef the deadline policy of {@link EndpointPolicies}
 * @param replay how the runtime replays the endpoint's results; {@code null} when it does not
 */
public record EndpointContract(String requestSchemaRef, String responseSchemaRef, int status,
        String timeoutPolicyRef, Replay replay) {

    private static final Set<Integer> STATUSES = Set.of(200, 201, 202, 204);

    /**
     * Checks the contract.
     *
     * @throws IllegalArgumentException when a schema reference is blank, the status is not a success status or the
     *     runtime does not know the timeout policy
     */
    public EndpointContract {
        requestSchemaRef = schemaRef(requestSchemaRef, "request", "takes no input");
        responseSchemaRef = schemaRef(responseSchemaRef, "response", "answers without a body");
        if (!STATUSES.contains(status)) {
            throw new IllegalArgumentException("a successful endpoint answers 200, 201, 202 or 204, not " + status);
        }
        timeoutPolicyRef = EndpointPolicies.timeout(timeoutPolicyRef);
    }

    private static String schemaRef(String value, String kind, String without) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("an endpoint names its " + kind + " schema; one that " + without
                + " names an empty one");
        }
        return value.trim();
    }

    /**
     * How the runtime replays the results of an endpoint that declares {@code idempotency.mode: required} (root
     * BRX-RS-MANIFEST-018; standard-link plan point 10a).
     *
     * <p>A plugin's endpoint keeps its answer in its own unit of work. An operational endpoint has none, so it names the
     * one internal contract it writes through, and the record goes with that write (root BRX-RS-HOST-020; idempotency
     * design §5.6, D79).</p>
     *
     * @param handlerId the manifest's {@code handlerId}, which names the entry in the owner's table
     * @param retention how long a result is kept
     * @param writeContract the operational endpoint's write contract, or {@code null} for a plugin's endpoint
     * @param writeOwner the module that provides that contract and keeps the record, known once the contracts are bound
     */
    public record Replay(String handlerId, Duration retention, String writeContract, String writeOwner) {

        /**
         * Checks the replay.
         */
        public Replay {
            if (handlerId == null || handlerId.isBlank()) {
                throw new IllegalArgumentException("an endpoint whose results are replayed names its handlerId");
            }
            Objects.requireNonNull(retention, "retention must not be null");
        }

        /**
         * Creates the replay of a plugin's endpoint.
         *
         * @param handlerId the manifest's {@code handlerId}, which names the entry in the owner's table
         * @param retention how long a result is kept
         */
        public Replay(String handlerId, Duration retention) {
            this(handlerId, retention, null, null);
        }

        /**
         * Returns whether the record goes with a write through an internal contract.
         *
         * @return {@code true} for an operational endpoint
         */
        public boolean throughContract() {
            return writeContract != null;
        }
    }

    /**
     * Returns this contract once its write contract's owner is known.
     *
     * @param owner the module that provides the write contract
     * @return the contract
     */
    public EndpointContract writingTo(String owner) {
        return new EndpointContract(requestSchemaRef, responseSchemaRef, status, timeoutPolicyRef,
            new Replay(replay.handlerId(), replay.retention(), replay.writeContract(), owner));
    }

    /**
     * Creates a contract of an endpoint whose results are not replayed.
     *
     * @param requestSchemaRef the request's schema reference
     * @param responseSchemaRef the response's schema reference
     * @param status the status a success answers with
     * @param timeoutPolicyRef the declared timeout policy
     */
    public EndpointContract(String requestSchemaRef, String responseSchemaRef, int status, String timeoutPolicyRef) {
        this(requestSchemaRef, responseSchemaRef, status, timeoutPolicyRef, null);
    }

    /**
     * Creates a contract with the host's endpoint deadline.
     *
     * @param requestSchemaRef the request's schema reference
     * @param responseSchemaRef the response's schema reference
     * @param status the status a success answers with
     */
    public EndpointContract(String requestSchemaRef, String responseSchemaRef, int status) {
        this(requestSchemaRef, responseSchemaRef, status, EndpointPolicies.TIMEOUT_DEFAULT);
    }
}
