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

import java.util.concurrent.CompletionStage;

/**
 * The handler of an HTTP endpoint a manifest declares, a plugin's or a platform operational module's (root
 * BRX-RS-MANIFEST-018, MANIFEST-021 to MANIFEST-024, §5.4).
 *
 * <p>The runtime builds {@code I} from the request, the body of a {@code POST}, {@code PUT} or {@code PATCH} or the
 * query parameters of a {@code GET} or {@code DELETE}, together with the path variables, after checking them
 * against the manifest's {@code request.schemaRef}. It answers with the manifest's {@code response.status} and the
 * handler's {@code O}, which it checks against {@code response.schemaRef}. The handler writes no status, header or
 * error body: an expected failure throws a {@link io.runtime.sdk.error.BrixException} whose code names its
 * {@link io.runtime.sdk.error.ErrorCategory}.</p>
 *
 * <p>The runtime reads the request into {@code I}, the type argument the implementing class gives this interface, in
 * its {@code implements} clause or through a superclass or an interface, so a handler is a class that names it:
 * {@code Void} for a request without parameters. The runtime starts no handler whose class names none, such as a
 * lambda or a method reference, and none that names {@code Object}.</p>
 *
 * @param <I> the request, as the request schema describes it
 * @param <O> the response, as the response schema describes it
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public interface EndpointHandler<I, O> {

    /**
     * Handles one request.
     *
     * @param invocation the checked request, the verified caller, tenant, trace, deadline and cancellation
     * @return completes with the response, or exceptionally with the failure
     * @since 3.3.0
     */
    CompletionStage<O> handle(EndpointInvocation<I> invocation);
}
