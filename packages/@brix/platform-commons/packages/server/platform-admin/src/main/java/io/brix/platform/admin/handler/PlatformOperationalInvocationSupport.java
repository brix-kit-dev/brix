/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import io.runtime.sdk.plugin.EndpointInvocation;

final class PlatformOperationalInvocationSupport {

    private PlatformOperationalInvocationSupport() {
    }

    /**
     * The platform administrator calling. Every platform entry that asks for one requires a platform token and forbids
     * a tenant context, so the runtime has refused a call with a tenant context or without a verified actor before the
     * handler, with its own {@code endpoint.*} codes; a platform token names the administrator's identity id as its
     * subject, which the runtime verified. A call that still gets here otherwise is the platform's own error, answered
     * 500 {@code platform.unknown} (standard-link queue item 39, 39d, D263).
     *
     * @param invocation the call
     * @return the administrator's identity id
     */
    static Long requirePlatformActorId(EndpointInvocation<?> invocation) {
        if (invocation.scope().tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a platform entry a tenant context, which it forbids");
        }
        String value = invocation.caller().principalId().orElseThrow(() -> new IllegalStateException(
            "The runtime handed a platform entry no verified actor, which it requires"));
        long parsed;
        try {
            parsed = Long.parseLong(value);
        } catch (NumberFormatException notAnId) {
            throw new IllegalStateException("The verified subject of a platform token is not an identity id", notAnId);
        }
        if (parsed <= 0) {
            throw new IllegalStateException("The verified subject of a platform token is not an identity id");
        }
        return parsed;
    }

    static String platformOperatorRef(Long platformActorId) {
        if (platformActorId == null || platformActorId <= 0) {
            throw new IllegalArgumentException("platform actor is required");
        }
        return "platform-identity:" + platformActorId;
    }
}
