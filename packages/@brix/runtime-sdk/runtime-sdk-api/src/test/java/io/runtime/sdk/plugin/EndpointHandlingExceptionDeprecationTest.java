/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package io.runtime.sdk.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@code EndpointHandlingException}, with which the thrower chose the status of a handler's expected failure, is
 * deprecated for removal (root BRX-RS-CAP-022, CAP-023; standard-link plan queue item 39, 39b, D264): since 3.3.0,
 * removed in 4.0.0. A handler throws a {@code BrixException} whose code declares its category, and the runtime answers
 * with the status of that category (root BRX-RS-MANIFEST-022, ERROR-018, ERROR-019).
 */
class EndpointHandlingExceptionDeprecationTest {

    @Test
    @SuppressWarnings({"deprecation", "removal"})
    void itIsDeprecatedForRemovalSince330() {
        Deprecated deprecated = EndpointHandlingException.class.getAnnotation(Deprecated.class);

        assertNotNull(deprecated, "EndpointHandlingException is deprecated");
        assertTrue(deprecated.forRemoval(), "EndpointHandlingException is deprecated for removal");
        assertEquals("3.3.0", deprecated.since(), "EndpointHandlingException is deprecated since 3.3.0");
    }
}
