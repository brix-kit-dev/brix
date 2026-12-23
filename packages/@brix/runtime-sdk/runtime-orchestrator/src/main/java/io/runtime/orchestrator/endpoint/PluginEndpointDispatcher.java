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
package io.runtime.orchestrator.endpoint;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Runtime-owned dispatcher for manifest-declared plugin endpoints.
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public interface PluginEndpointDispatcher {

    /**
     * Atomically replaces the complete Host route snapshot.
     *
     * @param routes manifest-backed routes
     */
    void replaceSnapshot(Collection<EndpointRoute> routes);

    /**
     * Atomically replaces the complete Host route snapshot together with the
     * tenant grant table of the same entry generation.
     *
     * <p>Dispatchers that do not authorize tenant callers ignore the table.</p>
     *
     * @param routes manifest-backed routes
     * @param grants tenant grant table built from the same selected plugins
     * @since 3.2.0
     */
    default void replaceSnapshot(Collection<EndpointRoute> routes, TenantGrantTable grants) {
        replaceSnapshot(routes);
    }

    /**
     * Invokes a published endpoint (root BRX-RS-MANIFEST-022, 3.4.0; standard-link plan queue item 10, Q10b, D130). Its
     * body comes unread, and the dispatcher reads it after the call's access checks, so a call they refuse never has
     * its body read. It reads the body of every call it lets through, also of a {@code GET}: when the host cannot read
     * a query, {@code queryParameters} is empty and the body says so. This is the one way in: the dispatcher takes no
     * body read already (convergence list point 45k-2b-2).
     *
     * <p>It reports the trace id it gave the call (root BRX-RS-ERROR-013): the caller writes it into the error envelope
     * and its log lines. A dispatcher that makes no trace ids reports none.</p>
     *
     * @param method request method
     * @param path request path as the client sent it
     * @param body the request's body, not read yet; one that reads as {@code null} when the request has none
     * @param queryParameters query parameters
     * @param headers request headers
     * @param traceIds receives the call's trace id once the route is found
     * @return the answer, never {@code null}
     * @throws EndpointRequestInvalidException when the body is not JSON text, or the request's query cannot be read
     * @throws EndpointMediaTypeUnsupportedException when the body's content type is not JSON
     * @throws EndpointRequestTooLargeException when the body is longer than the host takes
     * @throws EndpointRequestTimeoutException when the body does not arrive in the time the host waits for it
     * @since 3.4.0
     */
    EndpointResponse invoke(
            String method,
            String path,
            EndpointRequestBody body,
            Map<String, List<String>> queryParameters,
            Map<String, List<String>> headers,
            Consumer<String> traceIds);

    /**
     * Returns the current immutable route snapshot.
     *
     * @return route snapshot
     */
    List<EndpointRoute> routes();

    /**
     * Clears all published routes.
     */
    default void clear() {
        replaceSnapshot(List.of());
    }

    /**
     * No-operation dispatcher for tests that do not exercise endpoints.
     *
     * @return dispatcher
     */
    static PluginEndpointDispatcher none() {
        return new PluginEndpointDispatcher() {
            @Override
            public void replaceSnapshot(Collection<EndpointRoute> routes) {
            }

            @Override
            public EndpointResponse invoke(
                    String method,
                    String path,
                    EndpointRequestBody body,
                    Map<String, List<String>> queryParameters,
                    Map<String, List<String>> headers,
                    Consumer<String> traceIds) {
                throw new EndpointDispatchException("No Runtime Shell endpoint dispatcher is configured");
            }

            @Override
            public List<EndpointRoute> routes() {
                return List.of();
            }
        };
    }
}
