/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import io.runtime.orchestrator.endpoint.EndpointContract;

/**
 * The schemas of endpoints whose tests are about the unit of work around a call, not its request or its answer. Every
 * endpoint names both its schemas, and the runtime checks every call against them (convergence list point 45k-2b-1):
 * here against schemas that take anything, kept with these tests.
 */
final class TestEndpointSchemas {

    /** A request schema that takes any JSON object. */
    static final String ANY_REQUEST = "brix://schemas/test-units-of-work/any-request/1.0.0";
    /** A response schema that takes any answer. */
    static final String ANY_ANSWER = "brix://schemas/test-units-of-work/any-answer/1.0.0";

    private TestEndpointSchemas() {
    }

    /**
     * Returns the contract of an endpoint that takes any request and answers 200 within the host's endpoint deadline.
     *
     * @return the contract
     */
    static EndpointContract any() {
        return new EndpointContract(ANY_REQUEST, ANY_ANSWER, 200);
    }
}
