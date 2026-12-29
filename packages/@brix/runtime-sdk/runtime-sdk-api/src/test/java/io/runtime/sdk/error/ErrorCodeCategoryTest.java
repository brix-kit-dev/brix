/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.error;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

class ErrorCodeCategoryTest {

    @Test
    void thePolicyAuditCodeDeclaresItsCategory() throws NoSuchMethodException {
        // Standard-link plan queue item 38, D225: the platform's own audit failed, which the caller cannot fix.
        assertEquals(PolicyAuditException.Code.class,
            PolicyAuditException.Code.class.getMethod("category").getDeclaringClass(), "Code declares category()");
        assertEquals(EnumSet.of(PolicyAuditException.Code.POLICY_USE_WRITE_FAILED),
            EnumSet.allOf(PolicyAuditException.Code.class), "every code is in the table");
        assertEquals(ErrorCategory.INTERNAL, PolicyAuditException.Code.POLICY_USE_WRITE_FAILED.category(),
            PolicyAuditException.Code.POLICY_USE_WRITE_FAILED.name());
    }

    @Test
    void everyErrorCodeOfTheApiDeclaresItsCategory() throws Exception {
        // Queue item 38, D225: every code of the API says what kind of failure it is, so a code a later version adds
        // cannot fall back on ErrorCode's default INTERNAL unseen; the default is for the codes of plugins. The classes
        // that implement ErrorCode are listed too, so one the scan misses cannot pass unseen either.
        Set<String> found = new TreeSet<>();
        for (Class<?> type : classesOfTheApi()) {
            if (ErrorCode.class.isAssignableFrom(type) && !type.isInterface() && !type.isAnonymousClass()) {
                found.add(type.getName());
                assertEquals(type, type.getMethod("category").getDeclaringClass(),
                    type.getName() + " declares category()");
            }
        }
        assertEquals(new TreeSet<>(Set.of(
            "io.runtime.sdk.capability.BrixExternalHttpException$Code",
            "io.runtime.sdk.capability.CommandSubmitException$Code",
            "io.runtime.sdk.capability.EventPublishException$Code",
            "io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability$IdentitySetupException$Code",
            "io.runtime.sdk.capability.NotificationException$Code",
            "io.runtime.sdk.capability.PersistenceCapabilityException$Code",
            "io.runtime.sdk.error.PolicyAuditException$Code",
            "io.runtime.sdk.query.BrixQueryException$Code")), found, "the classes of the API that implement ErrorCode");
    }

    /** Every class of the runtime-sdk-api artifact: its classes directory in a build, or its jar. */
    private static List<Class<?>> classesOfTheApi() throws Exception {
        Path root = Path.of(ErrorCode.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> files = new ArrayList<>();
        if (Files.isDirectory(root)) {
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(file -> file.toString().endsWith(".class"))
                    .forEach(file -> files.add(root.relativize(file).toString().replace('\\', '/')));
            }
        } else {
            try (JarFile jar = new JarFile(root.toFile())) {
                jar.stream().map(JarEntry::getName).filter(name -> name.endsWith(".class")).forEach(files::add);
            }
        }
        List<Class<?>> classes = new ArrayList<>();
        for (String file : files) {
            if (file.endsWith("module-info.class") || file.endsWith("package-info.class")) {
                continue;
            }
            String name = file.substring(0, file.length() - ".class".length()).replace('/', '.');
            classes.add(Class.forName(name, false, ErrorCodeCategoryTest.class.getClassLoader()));
        }
        return classes;
    }
}
