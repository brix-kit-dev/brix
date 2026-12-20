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

/**
 * Handler contract for a manifest-declared endpoint. The runtime starts an endpoint only when its handler is a
 * {@link TypedEndpointHandler}, whose request and response it checks against the manifest's schemas: a plugin with a
 * handler of another shape does not start (root BRX-RS-MANIFEST-018, MANIFEST-022; convergence list point 45k-2a).
 *
 * @param <I> endpoint request type
 * @param <O> endpoint response type
 * @author Runtime SDK Team
 * @since 3.0.10
 */
@FunctionalInterface
public interface EndpointHandler<I, O> {

    /**
     * Handles an endpoint request.
     *
     * @param request endpoint request
     * @return endpoint response
     */
    O handle(I request);
}
