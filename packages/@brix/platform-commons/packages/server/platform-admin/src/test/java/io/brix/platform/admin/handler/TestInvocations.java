/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.InvocationScope;
import io.runtime.sdk.plugin.TraceContext;

/** Calls as the runtime hands them to a handler of platform-admin: the request checked, the caller verified. */
final class TestInvocations {

    /** Where every call of these tests comes from, as the runtime judged it (point 45c-5, D290). */
    static final String ADDRESS = "203.0.113.10";

    /** The trace every call of these tests runs in. */
    static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    private TestInvocations() {
    }

    static <T> EndpointInvocation<T> call(T body, Optional<String> actorId, Optional<String> tenantId) {
        return new EndpointInvocation<>(body, new CallerIdentity("platform-admin", actorId, Optional.empty()),
            new InvocationScope(tenantId), AccessDecision.none(),
            new TraceContext("00-" + TRACE_ID + "-00f067aa0ba902b7-01", null), Instant.now().plusSeconds(30),
            CancellationSignal.none(), Optional.empty(), Set.of(), Optional.of(ADDRESS));
    }
}
