/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The rules a request or a response breaks, each once, in the order the runtime finds them: the first {@value #MOST},
 * as ASP.NET Core does, and none after their paths have {@value #LONGEST} characters in all, since the path of a member
 * hundreds of levels deep has thousands of them (standard-link plan point 4g of the 22).
 */
final class EndpointViolations {

    /** How many there are at most. */
    static final int MOST = 200;

    /** How many characters their paths have in all: as many as the body of a caller who has not signed in has bytes. */
    private static final int LONGEST = 16 * 1024;

    private final Set<EndpointSchemas.Violation> found = new LinkedHashSet<>();
    private int length;

    /**
     * Returns whether it takes no more, so that nobody need look for more.
     *
     * @return whether it is full; never while it is empty
     */
    boolean full() {
        return found.size() >= MOST || length >= LONGEST;
    }

    /**
     * Takes a violation, unless it is {@linkplain #full full} or has it already.
     *
     * @param path where, as in {@link EndpointSchemas.Violation}
     * @param rule the rule
     */
    void add(CharSequence path, String rule) {
        if (!full() && found.add(new EndpointSchemas.Violation(path.toString(), rule))) {
            length += path.length();
        }
    }

    /**
     * Returns what it has taken.
     *
     * @return the violations in their order, empty when there is none
     */
    List<EndpointSchemas.Violation> toList() {
        return List.copyOf(found);
    }
}
