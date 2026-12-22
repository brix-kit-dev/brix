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
 * Code binding surface for manifest-declared plugin entry points.
 *
 * <p>The YAML manifest declares endpoints, query providers, command handlers,
 * event subscriptions, and managed tasks. A plugin binds the factory of each
 * one during {@link BrixPlugin#configure} (root BRX-RS-MANIFEST-011, MANIFEST-013);
 * the Runtime Shell creates the handlers with the plugin's scoped
 * {@link PluginContext} when the plugin starts (MANIFEST-019), so a handler gets
 * its capabilities from its factory's context and needs no field the plugin
 * fills in {@code onStart}. The Runtime Shell rejects any mismatch between YAML
 * declarations and code bindings.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public interface PluginBootstrapContext {

    /**
     * Binds a manifest-declared endpoint to the factory of its handler. The handler is a {@link TypedEndpointHandler}:
     * the runtime does not start a plugin whose handler has another shape.
     *
     * @param handlerId the endpoint's handler id from the YAML manifest
     * @param factory creates the endpoint handler
     * @since 3.3.0
     */
    void bindEndpointHandlerFactory(String handlerId, HandlerFactory<? extends EndpointHandler<?, ?>> factory);

    /**
     * Binds a manifest-declared query provider to the factory of its handler.
     *
     * @param handlerId the query's handler id from the YAML manifest
     * @param factory creates the query handler
     * @since 3.3.0
     */
    void bindQueryHandlerFactory(String handlerId, HandlerFactory<? extends QueryHandler<?, ?>> factory);

    /**
     * Binds a manifest-declared command handler to its factory.
     *
     * @param handlerId the command's handler id from the YAML manifest
     * @param factory creates the command handler
     * @since 3.3.0
     */
    void bindCommandHandlerFactory(String handlerId, HandlerFactory<? extends CommandHandler<?>> factory);

    /**
     * Binds a manifest-declared event subscription to the factory of its handler (root BRX-RS-CAP-025).
     * The runtime creates the handler with the plugin's scoped context when the plugin starts.
     *
     * @param handlerId the subscription's handler id from the YAML manifest
     * @param factory creates the event handler
     */
    void bindEventHandlerFactory(String handlerId, HandlerFactory<? extends EventHandler<?>> factory);

    /**
     * Binds a manifest-declared managed task to its factory.
     *
     * @param handlerId the task's handler id from the YAML manifest
     * @param factory creates the managed task
     * @since 3.3.0
     */
    void bindTaskFactory(String handlerId, HandlerFactory<? extends ManagedTask> factory);
}
