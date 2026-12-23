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
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.EndpointInvocation;

/** Calls as the runtime hands them to a handler of platform-admin: the request checked, the caller verified. */
final class TestInvocations {

    /** Where every call of these tests comes from, as the runtime judged it (point 45c-5, D290). */
    static final String ADDRESS = "203.0.113.10";

    private TestInvocations() {
    }

    static <T> EndpointInvocation<T> call(T body, Optional<String> actorId, Optional<String> tenantId) {
        return new EndpointInvocation<>(body, tenantId, actorId, Optional.empty(), Optional.empty(), Optional.empty(),
            Set.of(), Optional.of("trace-1"), Instant.now().plusSeconds(30), AccessDecision.none(),
            CancellationSignal.none(), Optional.empty(), Optional.of(ADDRESS));
    }
}
