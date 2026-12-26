/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Standard-link plan §11.1, point 2b of the 22: what follows the causes of a failure comes to an end. */
class CausesTest {

    @Test
    void theFailureComesFirstAndWhereItCameFromLast() {
        Exception root = new IllegalArgumentException("root");
        Exception middle = new IllegalStateException("middle", root);
        Exception failure = new RuntimeException("failure", middle);

        assertEquals(List.of(failure, middle, root), Causes.of(failure).toList());
        assertSame(root, Causes.last(failure));
        assertSame(root, Causes.last(root));
        assertEquals(List.of(), Causes.of(null).toList());
    }

    @Test
    void causesInALoopEndToo() {
        Exception one = new IllegalStateException("one");
        Exception other = new IllegalArgumentException("other", one);
        one.initCause(other);

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertEquals(32, Causes.of(one).count());
            assertSame(other, Causes.last(one));
        });
    }
}
