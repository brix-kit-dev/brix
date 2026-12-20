/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

/**
 * Contracts for tests whose subject is neither the request's content nor the answer's. Every endpoint names both its
 * schemas, and the runtime checks every call against them (convergence list point 45k-2b-1): here against schemas that
 * take anything.
 */
public final class TestEndpointContracts {

    /** A request schema that takes any JSON object. */
    public static final String ANY_REQUEST = "brix://schemas/test-endpoints/any-request/1.0.0";
    /** A response schema that takes any answer. */
    public static final String ANY_ANSWER = "brix://schemas/test-endpoints/any-answer/1.0.0";
    /** The response schema of an answer without a body. */
    public static final String NO_CONTENT = "brix://schemas/test-endpoints/no-content/1.0.0";

    private TestEndpointContracts() {
    }

    /**
     * Returns the contract of an endpoint that takes any request and answers 200 within the host's endpoint deadline.
     *
     * @return the contract
     */
    public static EndpointContract any() {
        return new EndpointContract(ANY_REQUEST, ANY_ANSWER, 200);
    }

    /**
     * Returns the contract of an endpoint that takes any request and answers 200 within a declared deadline.
     *
     * @param timeoutPolicyRef the declared timeout policy
     * @return the contract
     */
    public static EndpointContract any(String timeoutPolicyRef) {
        return new EndpointContract(ANY_REQUEST, ANY_ANSWER, 200, timeoutPolicyRef);
    }
}
