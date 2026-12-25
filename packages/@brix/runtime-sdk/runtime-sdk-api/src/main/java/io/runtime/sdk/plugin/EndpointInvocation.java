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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * One call of an endpoint, as the runtime hands it to the handler (root BRX-RS-MANIFEST-022, MANIFEST-028, §5.4). The
 * runtime makes it once the call has passed its access checks and its request the endpoint's schema.
 *
 * <p>A handler reads the request through {@code body} alone: a path variable, and a query parameter of a {@code GET} or
 * {@code DELETE}, is a member of it. The call as it was sent, with its path, its query and its headers, is not here,
 * and neither is a Servlet or Spring type, a token or a registry (convergence list points 45l and 45u-6).</p>
 *
 * @param body the request, checked against the endpoint's request schema; {@code null} for a handler whose request type
 *        is {@code Void}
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
 * @param cancellation set when the deadline passes; long work checks it (root BRX-RS-MANIFEST-022; since 3.3.0). A caller
 *        that goes away before does not set it: the host does not learn of that while the handler runs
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
     * Creates the invocation; the runtime builds it.
     */
    public EndpointInvocation {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(actorId, "actorId must not be null");
        Objects.requireNonNull(identityEmail, "identityEmail must not be null");
        Objects.requireNonNull(tokenRole, "tokenRole must not be null");
        Objects.requireNonNull(tokenType, "tokenType must not be null");
        allowedActions = Set.copyOf(Objects.requireNonNull(allowedActions, "allowedActions must not be null"));
        Objects.requireNonNull(traceId, "traceId must not be null");
        Objects.requireNonNull(deadline, "deadline must not be null");
        Objects.requireNonNull(access, "access must not be null");
        Objects.requireNonNull(cancellation, "cancellation must not be null");
        Objects.requireNonNull(idempotency, "idempotency must not be null");
        Objects.requireNonNull(callerAddress, "callerAddress must not be null");
    }
}
