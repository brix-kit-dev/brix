/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointMetrics;
import io.runtime.orchestrator.endpoint.EndpointPolicies;
import io.runtime.orchestrator.endpoint.EndpointRequestBody;
import io.runtime.orchestrator.endpoint.EndpointTracing;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.OwnerUnitOfWorkEndpointBoundary;

/**
 * What a test passes to a dispatcher's one way in: a body not read yet, as the runtime's controller passes it, and a
 * receiver for the call's trace id (convergence list point 45k-2b-2). A body reads as the runtime reads the JSON text a
 * client sends, with every decimal digit.
 */
public final class TestEndpointCalls {

    /** The body of a request that has none. */
    public static final EndpointRequestBody NO_BODY = longest -> null;

    /** Takes the call's trace id and keeps nothing. */
    public static final Consumer<String> NO_TRACE = traceId -> { };

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TestEndpointCalls() {
    }

    /**
     * Returns the body a client sends as a value's JSON text.
     *
     * @param value the value; {@code null} for a request without a body
     * @return the body, not read yet
     */
    public static EndpointRequestBody bodyOf(Object value) {
        if (value == null) {
            return NO_BODY;
        }
        String text = JSON.writeValueAsString(value);
        return longest -> JSON.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(text);
    }

    /**
     * Returns what the runtime's controller passes on for an administrator of the platform who has just used their
     * passkey, which the endpoints of super-admin BRX-SA-AUTH-007 ask for.
     *
     * @param permissions the permissions of their token
     * @return the caller, as the dispatcher reads them
     */
    public static Map<String, List<String>> administrator(String... permissions) {
        return administrator(Instant.now(), List.of(permissions));
    }

    /**
     * Returns such an administrator who used their passkey at some time.
     *
     * @param confirmedAt when
     * @param permissions the permissions of their token
     * @return the caller, as the dispatcher reads them
     */
    public static Map<String, List<String>> administrator(Instant confirmedAt, List<String> permissions) {
        return Map.of(
            "x-actor-id", List.of("1001"),
            "x-auth-token-role", List.of("platform-admin"),
            "x-auth-token-type", List.of("access"),
            "x-auth-token-scope", List.of("PLATFORM"),
            "x-auth-permission", permissions,
            "x-auth-acr", List.of("brix:aal2-phr"),
            "x-auth-time", List.of(confirmedAt.toString()));
    }

    /**
     * Returns the host's dispatcher, for handlers without a database of their own: nothing is traced, measured or
     * replayed.
     *
     * @return the dispatcher, without routes
     */
    public static DefaultPluginEndpointDispatcher dispatcher() {
        return new DefaultPluginEndpointDispatcher(EndpointPolicies.Limits.defaults(Duration.ofSeconds(5)),
            new OwnerUnitOfWorkEndpointBoundary(OwnerPersistenceProvider.none()), JSON, EndpointTracing.NOOP,
            EndpointMetrics.NOOP, () -> null);
    }
}
