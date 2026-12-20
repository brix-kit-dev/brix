/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

/**
 * What an endpoint's contract holds (root BRX-RS-MANIFEST-017, MANIFEST-018; convergence list point 45k-2b-1).
 */
class EndpointContractTest {

    private static final String REQUEST = "brix://schemas/test-endpoints/create-thing-request/1.0.0";
    private static final String RESPONSE = "brix://schemas/test-endpoints/thing/1.0.0";

    @Test
    void aContractNamesBothItsSchemas() {
        // An answer without a body names its schema too, an empty one: no endpoint goes without either.
        for (String blank : Arrays.asList(null, "", "  ")) {
            IllegalArgumentException request = assertThrows(IllegalArgumentException.class,
                () -> new EndpointContract(blank, RESPONSE, 200));
            IllegalArgumentException response = assertThrows(IllegalArgumentException.class,
                () -> new EndpointContract(REQUEST, blank, 204));

            assertTrue(request.getMessage().contains("request schema"), request.getMessage());
            assertTrue(response.getMessage().contains("response schema"), response.getMessage());
        }
        assertEquals(REQUEST, new EndpointContract(" " + REQUEST + " ", RESPONSE, 200).requestSchemaRef());
    }
}
