/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.sdk.capability.AuthCapability;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * What a test passes to {@link PluginEndpointDispatcher#invoke}: a body not read yet, as the runtime's controller passes
 * it, and a receiver for the call's trace id (convergence list point 45k-2b-2). A body reads as the runtime reads the
 * JSON text a client sends, with every decimal digit.
 */
public final class TestEndpointCalls {

    /** The body of a request that has none. */
    public static final EndpointRequestBody NO_BODY = longest -> null;

    /** Takes the call's trace id and keeps nothing. */
    public static final Consumer<String> NO_TRACE = traceId -> { };

    /** Runs each handler, and the runtime's own work on an owner's records, without a unit of work. */
    public static final EndpointInvocationBoundary DIRECT = new Direct() { };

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
        return value == null ? NO_BODY : bodyText(JSON.writeValueAsString(value));
    }

    /**
     * Returns a body of JSON text.
     *
     * @param text the text
     * @return the body, not read yet
     */
    public static EndpointRequestBody bodyText(String text) {
        return longest -> EndpointNumbers.exactReader(JSON).readTree(text);
    }

    /**
     * Returns the host's dispatcher as a test without owners, tracing, meters and replays needs it.
     *
     * @param deadline the longest a handler may take
     * @return the dispatcher, without routes
     */
    public static DefaultPluginEndpointDispatcher dispatcher(Duration deadline) {
        return dispatcher(deadline, DIRECT);
    }

    /**
     * Returns such a dispatcher with a boundary of the test's own.
     *
     * @param deadline the longest a handler may take
     * @param boundary what runs around each handler
     * @return the dispatcher, without routes
     */
    public static DefaultPluginEndpointDispatcher dispatcher(Duration deadline, EndpointInvocationBoundary boundary) {
        return dispatcher(deadline, boundary, JSON);
    }

    /**
     * Returns such a dispatcher with a mapper of the test's own.
     *
     * @param deadline the longest a handler may take
     * @param boundary what runs around each handler
     * @param json reads the requests and writes the answers
     * @return the dispatcher, without routes
     */
    public static DefaultPluginEndpointDispatcher dispatcher(Duration deadline, EndpointInvocationBoundary boundary,
            ObjectMapper json) {
        return new DefaultPluginEndpointDispatcher(EndpointPolicies.Limits.defaults(deadline), boundary, json,
            EndpointTracing.NOOP, EndpointMetrics.NOOP, () -> null);
    }

    /**
     * Returns the host's controller.
     *
     * @param dispatcher takes the calls
     * @param caller who calls; {@code null} on a host without authentication
     * @return the controller
     */
    public static RuntimeShellEndpointController controller(PluginEndpointDispatcher dispatcher,
            Supplier<AuthCapability> caller) {
        return controller(dispatcher, caller, JSON);
    }

    /**
     * Returns the host's controller with a mapper of the test's own.
     *
     * @param dispatcher takes the calls
     * @param caller who calls; {@code null} on a host without authentication
     * @param json reads the requests' bodies
     * @return the controller
     */
    public static RuntimeShellEndpointController controller(PluginEndpointDispatcher dispatcher,
            Supplier<AuthCapability> caller, ObjectMapper json) {
        return new RuntimeShellEndpointController(dispatcher, new ObjectProvider<>() {
            @Override
            public Stream<AuthCapability> stream() {
                return Stream.ofNullable(caller.get());
            }
        }, json);
    }

    /** A boundary that adds nothing; a test overrides what it looks at. */
    public interface Direct extends EndpointInvocationBoundary {

        @Override
        default EndpointResponse invoke(EndpointRoute route, EndpointInvocation<?> invocation,
                Supplier<EndpointResponse> handlerCall) {
            return handlerCall.get();
        }

        @Override
        default <T> T inOwner(EndpointRoute route, String ownerId, Instant deadline, Supplier<T> work) {
            return work.get();
        }
    }
}
