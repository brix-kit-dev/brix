/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;

import io.infra.adapter.persistence.jpa.fixture.OwnedNote;

import jakarta.persistence.Entity;

/**
 * The shared persistence unit maps only the entities of owners that declare PersistenceCapability (root
 * BRX-RS-DATA-027; convergence list point 45r-2). The entity here has an artifact of its own: the test classes all
 * belong to the test owner.
 */
class EntityOwnersTest {

    private static final String STRAY = "com.example.stray.Stray";

    private final ApplicationContextRunner host = new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class))
        .withPropertyValues("spring.datasource.url=jdbc:h2:mem:strays-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
            "spring.jpa.hibernate.ddl-auto=create-drop");

    @TempDir
    private Path directory;
    private Path core;
    private Path server;

    @BeforeEach
    void compileTheEntity() throws Exception {
        core = Files.createDirectories(directory.resolve("stray-core"));
        server = Files.createDirectories(directory.resolve("stray-server"));
        Path source = Files.writeString(directory.resolve("Stray.java"), """
            package com.example.stray;

            @jakarta.persistence.Entity
            public class Stray {

                @jakarta.persistence.Id
                private Long id;
            }
            """);
        Path api = Path.of(Entity.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertEquals(0, ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, "-cp", api.toString(), "-d", core.toString(), source.toString()));
    }

    @Test
    void neitherAnEntityScanNorTheApplicationClassAddsAnEntity() throws Exception {
        for (Class<?> scan : List.of(SomebodysEntityScan.class, ApplicationAboveTheEntity.class)) {
            List<String> types = typesOfTheUnit(host.withUserConfiguration(scan));

            assertTrue(types.contains(OwnedNote.class.getName()), types.toString());
            assertFalse(types.contains(STRAY), scan.getSimpleName() + ": " + types);
        }
    }

    @Test
    void theEntitiesOfAnArtifactThatAManifestListsAreMapped() throws Exception {
        listedByAManifestThatRequires(
            "[{id: io.runtime.sdk.capability.PersistenceCapability, version: '>=3.2.0 <4.0.0'}]");

        List<String> types = typesOfTheUnit(host);

        assertTrue(types.contains(STRAY), types.toString());
        // A unit that holds it starts, too.
        assertNull(startupFailure(host.withUserConfiguration(SomebodysEntityScan.class)));
    }

    @Test
    void aHostDoesNotStartWithAnEntityOfNobodys() throws Exception {
        assertRefused(host.withUserConfiguration(SomebodysEntityScan.class),
            STRAY + " (no active plugin manifest is packaged with it or lists its artifact)");
    }

    @Test
    void aHostDoesNotStartWithAnEntityOfAnOwnerThatDeclaresNoPersistence() throws Exception {
        listedByAManifestThatRequires("[]");

        assertRefused(host.withUserConfiguration(SomebodysEntityScan.class),
            STRAY + " (the manifest of 'stray-owner' does not declare PersistenceCapability)");
    }

    @Test
    void aHostDoesNotStartWithAnEntityThatAMappingFileDeclaresWithoutAClass() throws Exception {
        Files.writeString(core.resolve("classless.hbm.xml"), """
            <?xml version="1.0"?>
            <hibernate-mapping xmlns="http://www.hibernate.org/xsd/orm/hbm">
                <class entity-name="Classless" table="classless">
                    <id name="id" type="long"/>
                </class>
            </hibernate-mapping>
            """);

        assertRefused(host.withPropertyValues("spring.jpa.mapping-resources=classless.hbm.xml"),
            "Classless (no active plugin manifest is packaged with it or lists its artifact)");
    }

    /** The types the adapter names; the unit itself, with all the test owner's entities at once, is not built. */
    private List<String> typesOfTheUnit(ApplicationContextRunner runner) throws Exception {
        List<String> types = new ArrayList<>();
        run(runner.withConfiguration(AutoConfigurations.of(ManifestEntityScanAutoConfiguration.class))
                .withInitializer(context ->
                    context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor())),
            context -> types.addAll(context.getBean(PersistenceManagedTypes.class).getManagedClassNames()));
        return types;
    }

    private void assertRefused(ApplicationContextRunner runner, String entity) throws Exception {
        Throwable refused = startupFailure(runner);

        assertNotNull(refused, "the host started");
        String message = NestedExceptionUtils.getMostSpecificCause(refused).getMessage();
        assertTrue(message.contains("[" + entity + "]"), message);
    }

    /** Of a host whose persistence unit somebody else put together, as Spring Boot's own scan does here. */
    private Throwable startupFailure(ApplicationContextRunner runner) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        run(runner.withConfiguration(AutoConfigurations.of(JpaPersistenceAutoConfiguration.class)),
            context -> failure.set(context.getStartupFailure()));
        return failure.get();
    }

    private void run(ApplicationContextRunner runner, ContextConsumer<AssertableApplicationContext> work)
            throws Exception {
        try (URLClassLoader artifacts = new URLClassLoader(
                new URL[] {core.toUri().toURL(), server.toUri().toURL()}, getClass().getClassLoader())) {
            runner.withClassLoader(artifacts).run(work);
        }
    }

    /** As a plugin's server artifact lists its core artifact, which is known by its Maven descriptor. */
    private void listedByAManifestThatRequires(String capabilities) throws Exception {
        Path descriptor = Files.createDirectories(core.resolve("META-INF/maven/com.example/stray-core"));
        Files.writeString(descriptor.resolve("pom.properties"), "version=3.3.0");
        Path manifest = Files.createDirectories(server.resolve("META-INF/brix"));
        Files.writeString(manifest.resolve("plugin-manifest.yaml"), """
            apiVersion: brix.io/v1
            kind: Plugin
            metadata:
              pluginId: stray-owner
              name: stray-owner
              version: 3.3.0
              vendor: Brix
              license: Apache-2.0
            runtime:
              compiledAgainst: 3.2.0
              supportedRange: ">=3.2.0 <4.0.0"
            modules:
              - groupId: com.example
                artifactId: stray-core
                version: 3.3.0
                moduleKind: plugin-core
            endpoints:
              provides: []
            capabilities:
              required: %s
              optional: []
            queries:
              provides: []
              consumes: []
            commands:
              provides: []
              consumes: []
            events:
              publishes: []
              subscribes: []
            tasks:
              provides: []
            """.formatted(capabilities));
    }

    @Configuration(proxyBeanMethods = false)
    @EntityScan(basePackages = "com.example.stray")
    static class SomebodysEntityScan {
    }

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage(basePackages = "com.example")
    static class ApplicationAboveTheEntity {
    }
}
