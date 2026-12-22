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

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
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
    void unknownOwnersHaveNoPersistence() {
        contextRunner.run(context ->
            assertFalse(context.getBean(OwnerPersistenceProvider.class).forOwner("not-a-plugin").isPresent()));
    }

    @Test
    void adapterCanBeDisabled() {
        jpaRunner
            .withPropertyValues("brix.persistence.enabled=false")
            .run(context -> {
                assertTrue(context.getStartupFailure() == null, () -> String.valueOf(context.getStartupFailure()));
                assertFalse(context.containsBean("ownerPersistenceUnits"));
                assertTrue(context.getBeansOfType(OwnerPersistenceProvider.class).isEmpty());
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
    static class OwnerModuleConfiguration {

        @Bean
        InjectedPersistence injectedPersistence(PersistenceCapability persistence) {
            return new InjectedPersistence(persistence);
        }

        record InjectedPersistence(PersistenceCapability persistence) {
        }
    }
}
