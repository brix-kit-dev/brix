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

/**
 * The runtime's one HTTP entry.
 *
 * <p>The endpoints that plugins and operational modules declare are published and called here and nowhere else (root
 * BRX-RS-MANIFEST-021): {@link io.runtime.orchestrator.endpoint.RuntimeShellEndpointController} takes a call from
 * Spring MVC, and {@link io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher} checks it against its
 * endpoint's access policy and schemas before the handler runs.</p>
 *
 * @since 3.0.5
 */
package io.runtime.orchestrator.endpoint;
