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
 * The capability contracts: what a plugin asks of the runtime.
 *
 * <p>A plugin names the capabilities it uses under {@code capabilities} in its manifest, each with the versions it
 * accepts, and takes them from its {@link io.runtime.sdk.plugin.PluginContext}: {@code require} for a required one,
 * {@code find} for an optional one, which is empty on a host without it (root BRX-RS-CAP-005, CAP-025). Which adapter
 * stands behind a contract is the host's choice, and a plugin does not see it.</p>
 *
 * @since 3.0.0
 */
package io.runtime.sdk.capability;
