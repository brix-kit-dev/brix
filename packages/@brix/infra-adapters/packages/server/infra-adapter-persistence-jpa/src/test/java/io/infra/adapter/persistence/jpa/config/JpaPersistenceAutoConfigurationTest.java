/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.infra.adapter.persistence.jpa.config.foreign.MailOutboxRow;
import io.infra.adapter.persistence.jpa.config.outbox.OutboxRow;
import io.infra.adapter.persistence.jpa.config.tenant.TenantRecord;
import io.infra.adapter.persistence.jpa.config.tenant.TenantRecordRepository;
import io.runtime.orchestrator.autoconfigure.HostEventBusGuardAutoConfiguration;
import io.runtime.orchestrator.autoconfigure.PluginSpringBeanGuardAutoConfiguration;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.orchestrator.persistence.TenantScopes;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.UnitOfWork;

class JpaPersistenceAutoConfigurationTest {

    private final ApplicationContextRunner jpaRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(
            DataSourceAutoConfiguration.class,
            TenantStatementVerifierAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            JpaPersistenceAutoConfiguration.class))
        .withPropertyValues(
            "spring.datasource.url=jdbc:h2:mem:auto-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            "spring.jpa.hibernate.ddl-auto=create-drop");

    private final ApplicationContextRunner contextRunner =
        jpaRunner.withUserConfiguration(OwnerModuleConfiguration.class);

    @Test
    void injectedCapabilityBelongsToTheInjectingModulesOwner() {
        contextRunner.run(context -> {
            assertTrue(context.getStartupFailure() == null, () -> String.valueOf(context.getStartupFailure()));
            OwnerPersistenceProvider provider = context.getBean(OwnerPersistenceProvider.class);
            PersistenceCapability injected = context.getBean(OwnerModuleConfiguration.InjectedPersistence.class)
                .persistence();

            assertSame(provider.forOwner("test-owner").orElseThrow(), injected);
            assertTrue(injected.toString().contains("test-owner"));
        });
    }

    @Test
    void ownerRepositoriesWorkInsideTheirTenant() {
        contextRunner.run(context -> {
            PersistenceCapability persistence = context.getBean(OwnerModuleConfiguration.InjectedPersistence.class)
                .persistence();
            TenantRecordRepository records = persistence.repository(TenantRecordRepository.class);

            TenantScopes.within(TenantScope.tenant(7L), () -> persistence.unitOfWork()
                .required(() -> records.save(new TenantRecord(1L, 7L, "stored"))));

            assertEquals("stored", TenantScopes.within(TenantScope.tenant(7L), () -> persistence.unitOfWork()
                .readOnly(() -> records.findByLabel("stored").orElseThrow().getLabel())));
            assertFalse(TenantScopes.within(TenantScope.tenant(8L), () -> persistence.unitOfWork()
                .readOnly(() -> records.findByLabel("stored").isPresent())));
        });
    }

    @Test
    void itSaysWhetherTheThreadIsInsideAUnitOfWork() {
        // Item 22 of the 22, D418: the runtime sends no call to an external service while one is open, reading or not.
        contextRunner.run(context -> {
            OwnerPersistenceProvider owners = context.getBean(OwnerPersistenceProvider.class);
            UnitOfWork unitOfWork = owners.forOwner("test-owner").orElseThrow().unitOfWork();

            assertFalse(owners.inUnitOfWork());
            assertTrue(unitOfWork.required(owners::inUnitOfWork), "before its first statement, too");
            assertTrue(unitOfWork.readOnly(owners::inUnitOfWork));
            assertFalse(owners.inUnitOfWork());
        });
    }

    @Test
    void aCommitCallbackIsStillInsideItsUnitOfWork() {
        // The connection goes back after the callbacks, also when one of them had a unit of work of its own meanwhile.
        contextRunner.run(context -> {
            OwnerPersistenceProvider owners = context.getBean(OwnerPersistenceProvider.class);
            UnitOfWork unitOfWork = owners.forOwner("test-owner").orElseThrow().unitOfWork();
            List<Boolean> inside = new ArrayList<>();

            unitOfWork.required(() -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        inside.add(owners.inUnitOfWork());
                        unitOfWork.readOnly(() -> null);
                        inside.add(owners.inUnitOfWork());
                    }

                    @Override
                    public void afterCompletion(int status) {
                        inside.add(owners.inUnitOfWork());
                        unitOfWork.readOnly(() -> null);
                        inside.add(owners.inUnitOfWork());
                    }
                });
                return null;
            });

            assertEquals(List.of(true, true, true, true), inside);
            assertFalse(owners.inUnitOfWork());
        });
    }

    @Test
    void tenantRowsNeedATenantScope() {
        contextRunner.run(context -> {
            PersistenceCapability persistence = context.getBean(OwnerModuleConfiguration.InjectedPersistence.class)
                .persistence();
            TenantRecordRepository records = persistence.repository(TenantRecordRepository.class);

            PersistenceCapabilityException failure = assertThrows(PersistenceCapabilityException.class,
                () -> persistence.unitOfWork().readOnly(() -> records.findByLabel("stored")));
            assertEquals(PersistenceCapabilityException.Code.TENANT_SCOPE_REQUIRED, failure.code());
        });
    }

    @Test
    void theOwnersOutboxBusIsInjectedOnlyByItsQualifier() {
        // D249, D259: plain injection takes no event bus, so the Host's guard lets the owners' buses be.
        jpaRunner
            .withConfiguration(AutoConfigurations.of(HostEventBusGuardAutoConfiguration.class))
            .withUserConfiguration(OwnerModuleConfiguration.class, OwnerEventsConfiguration.class)
            .run(context -> {
                assertTrue(context.getStartupFailure() == null, () -> String.valueOf(context.getStartupFailure()));
                OwnerEventsConfiguration.InjectedEvents injected = context.getBean(OwnerEventsConfiguration.InjectedEvents.class);

                assertNull(injected.plain());
                assertSame(context.getBean(OwnerPersistenceProvider.class).eventBusFor("test-owner").orElseThrow(),
                    injected.owner());
            });
    }

    @Test
    void aHostDoesNotStartWithARepositoryTheContainerBuiltForAPlugin() {
        // Root BRX-RS-DATA-025, BRX-RS-DATA-026 (convergence list point 45p-3b): by an annotation of somebody's, and by
        // Spring Boot's own scan where the Host's application class stands above the plugin's packages.
        for (Class<?> configuration : List.of(ContainerRepositories.class, ApplicationAboveThePlugin.class)) {
            jpaRunner
                .withConfiguration(AutoConfigurations.of(DataJpaRepositoriesAutoConfiguration.class,
                    PluginSpringBeanGuardAutoConfiguration.class))
                .withUserConfiguration(OwnerModuleConfiguration.class, configuration)
                .run(context -> {
                    Throwable refused = context.getStartupFailure();
                    assertTrue(refused instanceof IllegalStateException,
                        configuration.getSimpleName() + ": " + refused);
                    assertTrue(refused.getMessage().contains("[tenantRecordRepository (Spring Data repository, "
                        + TenantRecordRepository.class.getName() + ", plugin test-owner)]"), refused.getMessage());
                });
        }
    }

    @Test
    void theRepositoriesOfPersistenceCapabilityAreNoBeansSoTheHostStarts() {
        jpaRunner
            .withConfiguration(AutoConfigurations.of(DataJpaRepositoriesAutoConfiguration.class,
                PluginSpringBeanGuardAutoConfiguration.class))
            .withUserConfiguration(OwnerModuleConfiguration.class, ApplicationInAPackageOfItsOwn.class)
            .run(context -> {
                assertTrue(context.getStartupFailure() == null, () -> String.valueOf(context.getStartupFailure()));
                PersistenceCapability persistence = context.getBean(OwnerModuleConfiguration.InjectedPersistence.class)
                    .persistence();

                assertTrue(persistence.repository(TenantRecordRepository.class) != null);
                assertTrue(context.getBeansOfType(TenantRecordRepository.class).isEmpty());
            });
    }

    @Test
    void anOwnerWithAnEntityOnItsOutboxGetsNoPersistence() {
        assertRefused(jpaRunner.withUserConfiguration(EntityOnTheOutbox.class),
            OutboxRow.class.getName() + " maps table test_owner_outbox");
    }

    @Test
    void anOwnerWithAnEntityOnAnotherPluginsOutboxGetsNoPersistence(@TempDir Path mail) throws IOException {
        // The other plugin declares no persistence, and its manifest is all that is here of it.
        Path manifests = Files.createDirectories(mail.resolve("META-INF/brix"));
        Files.writeString(manifests.resolve("plugin-manifest.yaml"), """
            apiVersion: brix.io/v1
            kind: Plugin
            metadata:
              pluginId: app-mail
              name: app-mail
              version: 3.3.0
              vendor: Brix
              license: Apache-2.0
            runtime:
              compiledAgainst: 3.2.0
              supportedRange: ">=3.2.0 <4.0.0"
            modules:
              - groupId: io.brix
                artifactId: mail-server
                version: 3.3.0
                moduleKind: plugin-server
            endpoints: {provides: []}
            capabilities: {required: [], optional: []}
            queries: {provides: [], consumes: []}
            commands: {provides: [], consumes: []}
            events: {publishes: [], subscribes: []}
            tasks: {provides: []}
            data: {storageId: mail, migrationLocation: db/migration/mail}
            """);
        try (URLClassLoader artifacts =
                new URLClassLoader(new URL[] {mail.toUri().toURL()}, getClass().getClassLoader())) {
            assertRefused(
                jpaRunner.withUserConfiguration(EntityOnAnothersOutbox.class).withClassLoader(artifacts),
                MailOutboxRow.class.getName() + " maps table mail_outbox");
        }
    }

    private static void assertRefused(ApplicationContextRunner runner, String reason) {
        runner.run(context -> {
            OwnerPersistenceProvider owners = context.getBean(OwnerPersistenceProvider.class);

            PersistenceCapabilityException refused =
                assertThrows(PersistenceCapabilityException.class, () -> owners.forOwner("test-owner"));

            assertEquals(PersistenceCapabilityException.Code.REPOSITORY_REJECTED, refused.code());
            assertTrue(refused.getCause().getMessage().contains(reason), refused.getCause().getMessage());
        });
    }

    @Test
    void unknownOwnersHaveNoPersistence() {
        contextRunner.run(context ->
            assertFalse(context.getBean(OwnerPersistenceProvider.class).forOwner("not-a-plugin").isPresent()));
    }

    @Test
    void noSettingSwitchesTheOwnersPersistenceOff() {
        jpaRunner.withPropertyValues("brix.persistence.enabled=false")
            .run(context -> assertEquals(1, context.getBeansOfType(OwnerPersistenceProvider.class).size()));
    }

    @Test
    void noSettingSwitchesTheCheckOfTheOwnersTablesOff() {
        // Root BRX-RS-DATA-031, BRX-RS-DATA-035 (convergence list point 45s-4): the owner's table is not there.
        jpaRunner.withUserConfiguration(OwnerScan.class)
            .withPropertyValues("brix.persistence.schema-validation=false", "spring.jpa.hibernate.ddl-auto=none")
            .run(context -> {
                OwnerPersistenceProvider owners = context.getBean(OwnerPersistenceProvider.class);

                PersistenceCapabilityException refused =
                    assertThrows(PersistenceCapabilityException.class, () -> owners.forOwner("test-owner"));

                assertTrue(refused.getCause().getMessage().contains("failed validation"),
                    refused.getCause().getMessage());
            });
    }

    /** A module of the test owner that publishes through its outbox; plain injection finds no bus. */
    @Configuration(proxyBeanMethods = false)
    static class OwnerEventsConfiguration {

        @Bean
        InjectedEvents injectedEvents(
                @Qualifier("ownerOutboxEventBus") EventBusCapability owner, ObjectProvider<EventBusCapability> plain) {
            return new InjectedEvents(owner, plain.getIfAvailable());
        }

        record InjectedEvents(EventBusCapability owner, EventBusCapability plain) {
        }
    }

    /** As older plugins and Hosts had the container build a plugin's repositories. */
    @Configuration(proxyBeanMethods = false)
    @EnableJpaRepositories(basePackageClasses = TenantRecordRepository.class)
    static class ContainerRepositories {
    }

    /** An application class whose package holds the plugin's: Spring Boot looks for repositories below it. */
    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage(basePackageClasses = TenantRecordRepository.class)
    static class ApplicationAboveThePlugin {
    }

    /** An application class as the Hosts of the platform have it: nothing of a plugin's is below its package. */
    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage(basePackages = "com.example.host")
    static class ApplicationInAPackageOfItsOwn {
    }

    @Configuration(proxyBeanMethods = false)
    @EntityScan(basePackageClasses = TenantRecord.class)
    static class OwnerScan {
    }

    @Configuration(proxyBeanMethods = false)
    @EntityScan(basePackageClasses = OutboxRow.class)
    static class EntityOnTheOutbox {
    }

    @Configuration(proxyBeanMethods = false)
    @EntityScan(basePackageClasses = MailOutboxRow.class)
    static class EntityOnAnothersOutbox {
    }

    @Configuration(proxyBeanMethods = false)
    @EntityScan(basePackageClasses = TenantRecord.class)
    static class OwnerModuleConfiguration {

        @Bean
        InjectedPersistence injectedPersistence(PersistenceCapability persistence) {
            return new InjectedPersistence(persistence);
        }

        record InjectedPersistence(PersistenceCapability persistence) {
        }
    }
}
