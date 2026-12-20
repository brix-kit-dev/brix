/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URL;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Controller;

/**
 * The runtime has one HTTP entry: the bridge to the dispatcher, which checks every call against the access policy of
 * its endpoint (root BRX-RS-MANIFEST-021, BRX-RS-SECURITY-001). A controller beside it answers calls nobody checked
 * (standard-link plan D294).
 */
class HttpEntryPointTest {

    @Test
    void theBridgeToTheDispatcherIsTheRuntimesOnlyController() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
        URL production = locationOf(RuntimeShellEndpointController.class);

        Set<String> controllers = new TreeSet<>();
        for (BeanDefinition candidate : scan.findCandidateComponents("io.runtime.orchestrator")) {
            Class<?> type = Class.forName(candidate.getBeanClassName(), false, getClass().getClassLoader());
            // The tests' own controllers stand in for a host and are not the runtime's.
            if (production.equals(locationOf(type))) {
                controllers.add(type.getName());
            }
        }

        assertEquals(Set.of(RuntimeShellEndpointController.class.getName()), controllers);
    }

    private static URL locationOf(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }
}
