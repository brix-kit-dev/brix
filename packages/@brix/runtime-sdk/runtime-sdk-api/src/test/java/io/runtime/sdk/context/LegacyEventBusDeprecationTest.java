/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package io.runtime.sdk.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.event.DomainEvent;
import io.runtime.sdk.event.IntegrationEvent;
import io.runtime.sdk.host.Host;
import io.runtime.sdk.support.AbstractModule;

/**
 * The legacy way to a host's event bus, which no host has since 3.3.0, is deprecated for removal (root BRX-RS-CAP-022,
 * CAP-023; standard-link plan queue item 40, 40d-2, D251): {@code RuntimeContext.getEventBus()},
 * {@code Host.getEventBus()} and {@code AbstractModule}'s {@code getEventBus()}, {@code publishEvent} and
 * {@code publishIntegrationEvent}. Code
 * compiled against them is warned until 4.0.0 removes them; a plugin publishes through the bus its
 * {@code PluginContext} gives it.
 */
class LegacyEventBusDeprecationTest {

    @Test
    @SuppressWarnings({"deprecation", "removal"})
    void theLegacyEventBusIsDeprecatedForRemovalSince330() throws NoSuchMethodException {
        Map<String, Method> methods = new LinkedHashMap<>();
        methods.put("RuntimeContext.getEventBus()", RuntimeContext.class.getDeclaredMethod("getEventBus"));
        methods.put("Host.getEventBus()", Host.class.getDeclaredMethod("getEventBus"));
        methods.put("AbstractModule.getEventBus()", AbstractModule.class.getDeclaredMethod("getEventBus"));
        methods.put("AbstractModule.publishEvent(DomainEvent)",
                AbstractModule.class.getDeclaredMethod("publishEvent", DomainEvent.class));
        methods.put("AbstractModule.publishIntegrationEvent(IntegrationEvent)",
                AbstractModule.class.getDeclaredMethod("publishIntegrationEvent", IntegrationEvent.class));

        methods.forEach((name, method) -> {
            Deprecated deprecated = method.getAnnotation(Deprecated.class);

            assertNotNull(deprecated, name + " is deprecated");
            assertTrue(deprecated.forRemoval(), name + " is deprecated for removal");
            assertEquals("3.3.0", deprecated.since(), name + " is deprecated since 3.3.0");
        });
    }
}
