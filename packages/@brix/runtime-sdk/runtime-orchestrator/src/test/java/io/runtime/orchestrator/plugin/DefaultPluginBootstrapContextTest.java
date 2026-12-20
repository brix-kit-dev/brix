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
package io.runtime.orchestrator.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.endpoint.TestEndpointAccessPolicies;
import io.runtime.orchestrator.endpoint.TestEndpointContracts;

class DefaultPluginBootstrapContextTest {

    @Test
    void recordsDeclaredEndpointBinding() {
        DefaultPluginBootstrapContext context = new DefaultPluginBootstrapContext(
            tenantList("tenant.list"));

        context.bindEndpoint("tenant.list", request -> "ok");

        assertEquals(1, context.endpoints().size());
    }

    @Test
    void rejectsUndeclaredAndDuplicateBindings() {
        DefaultPluginBootstrapContext context = new DefaultPluginBootstrapContext(
            tenantList("tenant.list"));

        assertThrows(PluginRuntimeException.class, () -> context.bindEndpoint("tenant.detail", request -> "ok"));
        context.bindEndpoint("tenant.list", request -> "ok");
        assertThrows(PluginRuntimeException.class, () -> context.bindEndpoint("tenant.list", request -> "ok"));
    }

    @Test
    void anEndpointFactoryIsRecordedUnderTheEndpointItsHandlerIdNames() {
        // Root BRX-RS-MANIFEST-011: endpoints are bound by handler id, to a factory.
        DefaultPluginBootstrapContext context = new DefaultPluginBootstrapContext(
            tenantList("tenant.list-handler"));

        context.bindEndpointHandlerFactory("tenant.list-handler", pluginContext -> request -> "ok");

        assertEquals(java.util.Set.of("tenant.list"), context.endpointHandlerFactories().keySet());
        assertThrows(PluginRuntimeException.class,
            () -> context.bindEndpoint("tenant.list", request -> "ok"), "one binding per endpoint");
        assertThrows(PluginRuntimeException.class,
            () -> context.bindEndpointHandlerFactory("tenant.detail-handler", pluginContext -> request -> "ok"));
    }

    @Test
    void anEndpointFactoryIsNotBoundUnderTheEndpointsOwnId() {
        // Root BRX-RS-MANIFEST-017: code binds by the handler id the manifest names, and by nothing else.
        DefaultPluginBootstrapContext context = new DefaultPluginBootstrapContext(
            tenantList("tenant.list-handler"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class,
            () -> context.bindEndpointHandlerFactory("tenant.list", pluginContext -> request -> "ok"));

        assertTrue(refused.getMessage().endsWith("attempted to bind undeclared endpoint handler 'tenant.list'"),
            refused.getMessage());
        assertTrue(context.endpointHandlerFactories().isEmpty());
    }

    private static PluginRuntimeDescriptor tenantList(String handlerId) {
        return PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
            .endpoint(new PluginRuntimeDescriptor.EndpointDeclaration("tenant.list", "GET", "/api/v1/tenants", handlerId,
                TestEndpointAccessPolicies.tenantActor("tenant:admin:read"), TestEndpointContracts.any()))
            .build();
    }
}
