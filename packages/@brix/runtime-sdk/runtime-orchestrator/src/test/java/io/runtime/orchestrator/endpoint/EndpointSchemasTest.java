/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;

import com.networknt.schema.Error;
import com.networknt.schema.ExecutionConfig;
import org.junit.jupiter.api.Test;

/**
 * What one check of a request may hold (standard-link plan point 4g of the 22).
 */
class EndpointSchemasTest {

    @Test
    void aCheckKeepsAsManyErrorsAsARefusalNamesAlsoInTheListAValidatorGivesIt() {
        EndpointSchemas.Execution check = new EndpointSchemas.Execution(ExecutionConfig.getInstance());

        assertEquals(EndpointViolations.MOST, keptOf(1_000, check));
        // As oneOf and anyOf do, which collect the errors of each choice on its own first.
        check.setErrors(new ArrayList<>());
        assertEquals(EndpointViolations.MOST, keptOf(1_000, check));
    }

    private static int keptOf(int errors, EndpointSchemas.Execution check) {
        Error error = Error.builder().keyword("type").build();
        for (int found = 0; found < errors; found++) {
            check.addError(error);
        }
        return check.getErrors().size();
    }
}
