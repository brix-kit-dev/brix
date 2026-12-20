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

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.runtime.orchestrator.endpoint.TestEndpointAccessPolicies;
import io.runtime.orchestrator.endpoint.TestEndpointContracts;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.ConsumedCommand;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.ConsumedQuery;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.DataDeclaration;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.EndpointDeclaration;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.EventPublication;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.EventSubscription;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.PermissionDeclaration;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.ProvidedCommand;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.ProvidedInternalContract;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.ProvidedQuery;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor.ProvidedTask;
import io.runtime.sdk.event.EventReliability;

/** A plugin's declarations are complete (root BRX-RS-MANIFEST-017, MANIFEST-025; standard-link plan D293). */
class PluginRuntimeDescriptorTest {

    @Test
    void anEndpointsAccessPolicyIsForItsMethod() {
        // Multi-tenant BRX-TENANT-AUTHZ-011; standard-link plan D300: whoever builds the declaration, public data is
        // only read without a permission.
        assertEquals("GET", openEndpoint("GET").method());
        for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
            IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, () -> openEndpoint(method));
            assertTrue(refused.getMessage().contains("'public-data' is for a GET, not for a " + method),
                refused.getMessage());
        }
    }

    private static EndpointDeclaration openEndpoint(String method) {
        return new EndpointDeclaration("orders.menu", method, "/api/v1/orders/menu", "orders.menu.v1",
            TestEndpointAccessPolicies.anonymous(), TestEndpointContracts.any());
    }

    static Stream<Record> declarations() {
        return Stream.of(
            new EndpointDeclaration("orders.list", "GET", "/api/v1/orders", "orders.list.v1",
                TestEndpointAccessPolicies.tenantActor("orders:read"), TestEndpointContracts.any()),
            new PermissionDeclaration("orders:read", List.of()),
            new EventPublication("OrderPlaced", "1.0.0", EventReliability.CRITICAL,
                "brix://schemas/orders/order-placed/1.0.0"),
            new EventSubscription("projection", "OrderPlaced", TestRanges.V1, "projection.v1", "event-standard",
                EventSubscription.PERSISTENT_INBOX, "event-envelope", "event-standard", "partition-serial",
                "orders-owner"),
            new ProvidedCommand("orders.cancel", "cancel.v1", "command-transient-retry", "command-standard",
                "partition-serial", "command-envelope", "declared-consumers", "command-key",
                "brix://schemas/orders/cancel/1.0.0"),
            new ConsumedCommand("stock.reserve", TestRanges.V1, true),
            new ProvidedQuery("orders.find", "brix://schemas/orders/find-order/1.0.0",
                "brix://schemas/orders/order/1.0.0", "find.v1", "query-caller-tenant", "declared-consumers",
                "query-interactive", "query-standard"),
            new ConsumedQuery("stock.level", TestRanges.V1, true, "query-interactive", "query-no-retry"),
            new ProvidedTask("orders.expire", "expire.v1", "task-platform", "plugin-service", "every:PT1H",
                "task-standard", "task-no-overlap", "task-no-retry", "task-instance-local",
                ProvidedTask.TRANSACTION_NONE),
            new ProvidedInternalContract("orders.desk", Runnable.class.getName(), "1.0.0", "orders.desk.provider",
                "orders", Set.of()));
    }

    @ParameterizedTest
    @MethodSource("declarations")
    @DisplayName("No declaration can leave out a field its manifest entry requires")
    void aDeclarationHasEveryRequiredField(Record declaration) throws Exception {
        RecordComponent[] components = declaration.getClass().getRecordComponents();
        Object[] complete = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            complete[i] = components[i].getAccessor().invoke(declaration);
        }
        Constructor<?> constructor = declaration.getClass().getDeclaredConstructor(
            Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new));
        assertEquals(1, declaration.getClass().getDeclaredConstructors().length, "no shorthand leaves a field out");
        assertEquals(declaration, constructor.newInstance(complete));

        for (int i = 0; i < components.length; i++) {
            for (Object missing : missing(components[i])) {
                Object[] incomplete = complete.clone();
                incomplete[i] = missing;
                InvocationTargetException refused = assertThrows(InvocationTargetException.class,
                    () -> constructor.newInstance(incomplete), components[i] + " = '" + missing + "'");
                Class<?> expected = components[i].getType() == String.class
                    ? IllegalArgumentException.class : NullPointerException.class;
                assertEquals(expected, refused.getCause().getClass(), components[i].toString());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"brix://schemas/orders/cancel", "brix://schemas/orders/cancel/",
        "brix://schemas/orders/cancel/latest", "brix://schemas/orders/cancel/1.0"})
    @DisplayName("A provided command or query has the version its request schema ends in, so there is always one")
    void aProvidedContractHasAVersion(String requestSchemaRef) {
        assertThrows(IllegalArgumentException.class, () -> new ProvidedCommand("orders.cancel", "cancel.v1",
            "command-transient-retry", "command-standard", "partition-serial", "command-envelope",
            "declared-consumers", "command-key", requestSchemaRef));
        assertThrows(IllegalArgumentException.class, () -> new ProvidedQuery("orders.find", requestSchemaRef,
            "brix://schemas/orders/order/1.0.0", "find.v1", "query-caller-tenant", "declared-consumers",
            "query-interactive", "query-standard"));
    }

    /** What a component refuses; the two fields a manifest may leave out have a default. */
    private static List<Object> missing(RecordComponent component) {
        if (component.getType().isPrimitive() || "replayableWrites".equals(component.getName())) {
            return List.of();
        }
        if (component.getType() != String.class) {
            return Arrays.asList((Object) null);
        }
        return "transaction".equals(component.getName()) ? List.of("", " ") : Arrays.asList(null, "", " ");
    }

    @Test
    @DisplayName("A plugin names its version and its runtimes, and its handler ids are those of its declarations")
    void thePluginNamesItsVersionAndItsHandlers() {
        assertThrows(IllegalArgumentException.class,
            () -> PluginRuntimeDescriptor.builder("orders", " ", TestRanges.RUNTIME));
        assertThrows(NullPointerException.class, () -> PluginRuntimeDescriptor.builder("orders", "1.0.0", null));

        PluginRuntimeDescriptor.Builder builder =
            PluginRuntimeDescriptor.builder("orders", "1.0.0", TestRanges.RUNTIME);
        declarations().forEach(declaration -> declare(builder, declaration));
        PluginRuntimeDescriptor orders = builder.build();

        assertEquals("orders.list", orders.requireEndpointOfHandler("orders.list.v1"));
        orders.requireQueryHandler("find.v1");
        orders.requireCommandHandler("cancel.v1");
        orders.requireEventHandler("projection.v1");
        orders.requireTask("expire.v1");
        assertThrows(PluginRuntimeException.class, () -> orders.requireQueryHandler("orders.find"));
        assertThrows(PluginRuntimeException.class, () -> orders.requireCommandHandler("orders.cancel"));
        assertThrows(PluginRuntimeException.class, () -> orders.requireEventHandler("OrderPlaced"));
        assertThrows(PluginRuntimeException.class, () -> orders.requireTask("orders.expire"));
    }

    private static void declare(PluginRuntimeDescriptor.Builder builder, Record declaration) {
        if (declaration instanceof EndpointDeclaration endpoint) {
            builder.endpoint(endpoint);
        } else if (declaration instanceof EventSubscription subscription) {
            builder.eventSubscription(subscription);
        } else if (declaration instanceof ProvidedCommand command) {
            builder.providedCommand(command);
        } else if (declaration instanceof ProvidedQuery query) {
            builder.providedQuery(query);
        } else if (declaration instanceof ProvidedTask task) {
            builder.providedTask(task);
        }
    }

    @Test
    @DisplayName("Every kind of declaration is checked here")
    void everyDeclarationIsCovered() {
        Set<Class<?>> checked = new java.util.HashSet<>(declarations().map(Object::getClass).toList());
        // The data section is optional, and so are its tables.
        checked.add(DataDeclaration.class);

        assertEquals(checked, new java.util.HashSet<>(Arrays.stream(PluginRuntimeDescriptor.class.getDeclaredClasses())
            .filter(Class::isRecord).toList()));
    }
}
