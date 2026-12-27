/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** A handler reads the id of its trace from the trace context (root §5.4). */
class TraceContextTest {

    @Test
    void namesItsTrace() {
        assertEquals("0123456789abcdef0123456789abcdef",
            new TraceContext("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01", null).traceId());
    }
}
