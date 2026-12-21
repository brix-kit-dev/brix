/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.runtime.sdk.plugin;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable invocation context for a manifest-declared endpoint handler.
 *
 * <p>The Runtime Shell constructs this value after route matching and boundary
 * checks. It intentionally exposes only typed request data and stable policy
 * context, never Servlet, Spring MVC, bearer-token, registry, or infrastructure
 * objects.</p>
 *
 * @param body schema-validated request body, or {@code null}
 * @param pathVariables path variables resolved from the manifest route template
 * @param queryParameters query parameters keyed by name
 * @param headers empty: a handler gets no header of the call, and what it may know of the call comes typed, as the
 *        runtime verified it (convergence list point 45l)
 * @param tenantId resolved tenant context, when the route policy requires one
 * @param actorId authenticated actor, when available
 * @param identityEmail authenticated identity email, when available
 * @param tokenRole authenticated token role, when available
 * @param tokenType authenticated token type, when available
 * @param allowedActions restricted actions allowed by the authenticated token
 * @param traceId request trace identifier, when available
 * @param deadline absolute invocation deadline
 * @param access authorization result of the Dispatcher; {@link AccessDecision#none()}
 *        when the endpoint declares no permission and has no verified tenant caller
 *        (since 3.2.0)
 * @param cancellation set when the deadline passes or the caller goes away; long work checks it (root
 *        BRX-RS-MANIFEST-022; since 3.3.0)
 * @param idempotency the key of this call, on an endpoint whose results the runtime replays (root BRX-RS-MANIFEST-022;
 *        standard-link plan point 10a; since 3.3.0)
 * @param callerAddress the IP address the call came from, as the host judged it: the one that a proxy the host trusts
 *        named, or else the address that connected. No header of the call is asked for it otherwise. It is personal
 *        data: a handler that records it masks it in logs (since 3.4.0)
 * @param <I> request body type
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public record EndpointInvocation<I>(
        I body,
        Map<String, String> pathVariables,
        Map<String, List<String>> queryParameters,
        Map<String, List<String>> headers,
        Optional<String> tenantId,
        Optional<String> actorId,
        Optional<String> identityEmail,
        Optional<String> tokenRole,
        Optional<String> tokenType,
        Set<String> allowedActions,
        Optional<String> traceId,
        Instant deadline,
        AccessDecision access,
        CancellationSignal cancellation,
        Optional<IdempotencyContext> idempotency,
        Optional<String> callerAddress) {

    /**
     * Creates an immutable endpoint invocation.
     */
    public EndpointInvocation {
        pathVariables = Map.copyOf(Objects.requireNonNull(pathVariables, "pathVariables must not be null"));
        queryParameters = copyMultiMap(queryParameters, "queryParameters");
        headers = copyMultiMap(headers, "headers");
        tenantId = tenantId != null ? tenantId : Optional.empty();
        actorId = actorId != null ? actorId : Optional.empty();
        identityEmail = identityEmail != null ? identityEmail : Optional.empty();
        tokenRole = tokenRole != null ? tokenRole : Optional.empty();
        tokenType = tokenType != null ? tokenType : Optional.empty();
        allowedActions = allowedActions != null ? Set.copyOf(allowedActions) : Set.of();
        traceId = traceId != null ? traceId : Optional.empty();
        deadline = Objects.requireNonNull(deadline, "deadline must not be null");
        access = access != null ? access : AccessDecision.none();
        cancellation = cancellation != null ? cancellation : CancellationSignal.none();
        idempotency = idempotency != null ? idempotency : Optional.empty();
        callerAddress = callerAddress != null ? callerAddress : Optional.empty();
    }

    /**
     * Creates an invocation of an endpoint whose results the runtime does not replay.
     */
    public EndpointInvocation(
            I body,
            Map<String, String> pathVariables,
            Map<String, List<String>> queryParameters,
            Map<String, List<String>> headers,
            Optional<String> tenantId,
            Optional<String> actorId,
            Optional<String> identityEmail,
            Optional<String> tokenRole,
            Optional<String> tokenType,
            Set<String> allowedActions,
            Optional<String> traceId,
            Instant deadline,
            AccessDecision access,
            CancellationSignal cancellation) {
        this(body, pathVariables, queryParameters, headers, tenantId, actorId, identityEmail, tokenRole, tokenType,
            allowedActions, traceId, deadline, access, cancellation, Optional.empty(), Optional.empty());
    }

    /**
     * Creates an invocation without a cancellation signal, as runtimes before 3.3.0 did.
     */
    public EndpointInvocation(
            I body,
            Map<String, String> pathVariables,
            Map<String, List<String>> queryParameters,
            Map<String, List<String>> headers,
            Optional<String> tenantId,
            Optional<String> actorId,
            Optional<String> identityEmail,
            Optional<String> tokenRole,
            Optional<String> tokenType,
            Set<String> allowedActions,
            Optional<String> traceId,
            Instant deadline,
            AccessDecision access) {
        this(body, pathVariables, queryParameters, headers, tenantId, actorId, identityEmail, tokenRole, tokenType,
            allowedActions, traceId, deadline, access, CancellationSignal.none());
    }

    /**
     * Returns the same invocation with another body, as the runtime makes it once it has built the typed request.
     *
     * @param typed the typed body
     * @param <B> its type
     * @return the invocation
     */
    public <B> EndpointInvocation<B> withBody(B typed) {
        return new EndpointInvocation<>(typed, pathVariables, queryParameters, headers, tenantId, actorId,
            identityEmail, tokenRole, tokenType, allowedActions, traceId, deadline, access, cancellation, idempotency,
            callerAddress);
    }

    /**
     * Creates an invocation without an authorization result.
     */
    public EndpointInvocation(
            I body,
            Map<String, String> pathVariables,
            Map<String, List<String>> queryParameters,
            Map<String, List<String>> headers,
            Optional<String> tenantId,
            Optional<String> actorId,
            Optional<String> identityEmail,
            Optional<String> tokenRole,
            Optional<String> tokenType,
            Set<String> allowedActions,
            Optional<String> traceId,
            Instant deadline) {
        this(
            body,
            pathVariables,
            queryParameters,
            headers,
            tenantId,
            actorId,
            identityEmail,
            tokenRole,
            tokenType,
            allowedActions,
            traceId,
            deadline,
            AccessDecision.none());
    }

    /**
     * Creates an invocation without extended authenticated identity details.
     */
    public EndpointInvocation(
            I body,
            Map<String, String> pathVariables,
            Map<String, List<String>> queryParameters,
            Map<String, List<String>> headers,
            Optional<String> tenantId,
            Optional<String> actorId,
            Optional<String> traceId,
            Instant deadline) {
        this(
            body,
            pathVariables,
            queryParameters,
            headers,
            tenantId,
            actorId,
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Set.of(),
            traceId,
            deadline);
    }

    private static Map<String, List<String>> copyMultiMap(Map<String, List<String>> source, String name) {
        Objects.requireNonNull(source, name + " must not be null");
        return source.entrySet().stream()
            .collect(java.util.stream.Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> List.copyOf(entry.getValue())));
    }
}
