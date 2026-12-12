/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;

import io.runtime.sdk.capability.EventBusCapability;

/**
 * platform-tenant publishes only through its own Owner bus (standard-link plan queue item 40, 40d-2, D257): the
 * admission service, which published {@code PrincipalJoinedEvent} through the host's direct bus and which nothing
 * called, is gone with its bean and its admission modes, and every bean that takes an {@link EventBusCapability}
 * takes the Owner bus by its name.
 */
class TenantAutoConfigurationEventBusTest {

    private static final String OWNER_BUS = "ownerOutboxEventBus";

    @Test
    void theAdmissionServiceIsGone() {
        for (String name : List.of(
                "io.brix.platform.tenant.service.PrincipalAdmissionService",
                "io.brix.platform.tenant.service.PrincipalAdmissionServiceImpl",
                "io.brix.platform.tenant.enums.AdmissionMode")) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(name), name + " is gone");
        }
    }

    @Test
    void everyBeanThatTakesAnEventBusTakesTheOwnerBus() {
        List<Parameter> buses = Arrays.stream(TenantAutoConfiguration.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Bean.class))
                .flatMap(method -> Arrays.stream(method.getParameters()))
                .filter(parameter -> parameter.getType() == EventBusCapability.class)
                .toList();

        assertFalse(buses.isEmpty(), "the first owner invitation service takes an event bus");
        for (Parameter bus : buses) {
            Qualifier qualifier = bus.getAnnotation(Qualifier.class);
            assertTrue(qualifier != null && OWNER_BUS.equals(qualifier.value()),
                    bus.getDeclaringExecutable().getName() + " takes the event bus named " + OWNER_BUS
                            + ", not an event bus plain injection takes");
        }
    }
}
