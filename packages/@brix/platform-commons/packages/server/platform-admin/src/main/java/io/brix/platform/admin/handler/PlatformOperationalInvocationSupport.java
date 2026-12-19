/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.Map;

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
        if (invocation.tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a platform entry a tenant context, which it forbids");
        }
        String value = invocation.actorId().orElseThrow(() -> new IllegalStateException(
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

    static Long requirePathLong(EndpointInvocation<?> invocation, String name) {
        String value = invocation.pathVariables().get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) {
                throw new IllegalArgumentException(name + " is required");
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(name + " is invalid", ex);
        }
    }

    static String platformOperatorRef(Long platformActorId) {
        if (platformActorId == null || platformActorId <= 0) {
            throw new IllegalArgumentException("platform actor is required");
        }
        return "platform-identity:" + platformActorId;
    }

    static String optionalString(Object body, String field) {
        if (body instanceof Map<?, ?> map) {
            Object value = map.get(field);
            return value == null ? null : String.valueOf(value);
        }
        return null;
    }

    static String requiredBearerToken(EndpointInvocation<?> invocation) {
        return invocation.headers().getOrDefault("authorization", java.util.List.of()).stream()
            .filter(value -> value != null && value.regionMatches(true, 0, "Bearer ", 0, 7))
            .map(value -> value.substring(7).trim())
            .filter(value -> !value.isBlank())
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("bearer token is required"));
    }

    /** The address that a login is recorded with, or {@code null}; both steps of the platform login name it. */
    static String clientIp(EndpointInvocation<?> invocation) {
        return invocation.headers().getOrDefault("x-forwarded-for", java.util.List.of()).stream()
            .filter(value -> value != null && !value.isBlank())
            .map(value -> value.split(",", 2)[0].trim())
            .filter(value -> !value.isBlank())
            .findFirst()
            .orElseGet(() -> invocation.headers().getOrDefault("x-real-ip", java.util.List.of()).stream()
                .filter(value -> value != null && !value.isBlank())
                .findFirst()
                .orElse(null));
    }

    static String requiredQueryParameter(EndpointInvocation<?> invocation, String name) {
        return invocation.queryParameters().getOrDefault(name, java.util.List.of()).stream()
            .filter(value -> value != null && !value.isBlank())
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException(name + " is required"));
    }
}
