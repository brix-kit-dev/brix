/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.sdk.plugin.TraceContext;

/**
 * The trace a message's envelope carries (root BRX-RS-MESSAGE-021, OTEL-002): that of the call the runtime admitted and
 * runs on this thread, or a new one outside any. It is not read from the logging context, which anyone may write to.
 *
 * @author Brix Platform Authors
 * @since 3.3.0
 */
final class MessageTrace {

    /** W3C's printable ASCII, up to the 512 characters of the outbox column. */
    private static final Pattern TRACESTATE = Pattern.compile("[ -~]{1,512}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private MessageTrace() {
    }

    /**
     * Returns the trace of the current call, or a new one. The call's {@code tracestate} may come from a delivered
     * message: one the outbox cannot take is left out, and the trace goes on without it (OTEL-004).
     */
    static TraceContext current() {
        Optional<TraceContext> call = RuntimeInvocations.current().flatMap(RuntimeInvocation::trace);
        if (call.isEmpty()) {
            return new TraceContext("00-" + randomHex(16) + "-" + randomHex(8) + "-01", null);
        }
        String state = call.get().tracestate();
        return state == null || TRACESTATE.matcher(state).matches() ? call.get()
            : new TraceContext(call.get().traceparent(), null);
    }

    private static String randomHex(int bytes) {
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        value[0] |= 1; // an id of zeros is none
        return HexFormat.of().formatHex(value);
    }
}
