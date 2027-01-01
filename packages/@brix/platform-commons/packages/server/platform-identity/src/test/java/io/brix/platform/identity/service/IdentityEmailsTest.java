/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import io.brix.platform.identity.core.SnowflakeIdGenerator;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.registry.Capability;

/**
 * The addresses behind the members of a tenant, which the tenant owner asks for all at once when it lists them, and the
 * account behind an address, for which it asks when it invites somebody.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=none")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = IdentityEmailsTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
class IdentityEmailsTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();

    @Autowired
    private IdentityRepository identities;

    @Autowired
    private PlatformTransactionManager transactions;

    @BeforeAll
    static void migrate() {
        DATABASE.migrate();
    }

    @AfterAll
    static void drop() throws SQLException {
        DATABASE.drop();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DATABASE.nameTo(registry);
    }

    @Test
    void everyAccountThatThereIsHasItsAddressWhateverItsStatus() throws SQLException {
        PlatformAdminRepository administrators = mock(PlatformAdminRepository.class);
        PlatformAdmin active = mock(PlatformAdmin.class);
        when(active.isActive()).thenReturn(true);
        when(administrators.findByIdentityId(7L)).thenReturn(Optional.of(active));
        FirstOwnerInviteeIdentitySetupCapability owner = owner(administrators);
        DATABASE.execute("""
            DELETE FROM sys_identity;
            INSERT INTO sys_identity (id, username, email, status) VALUES
                (7, 'seven', 'seven@example.invalid', 'ACTIVE'), (8, 'eight', 'eight@example.invalid', 'DISABLED'),
                (9, 'nine', 'nine@example.invalid', 'PENDING_SETUP'), (10, 'ten', 'ten@example.invalid', 'ACTIVE')""");

        assertEquals(Map.of(7L, "seven@example.invalid", 8L, "eight@example.invalid", 9L, "nine@example.invalid"),
            owner.findIdentityEmails(List.of(7L, 8L, 9L, 404L)),
            "7 administers the platform, 404 is nobody's, and nobody asked for 10");
        assertEquals(Map.of(), owner.findIdentityEmails(List.of()));
    }

    /** What is in the host's registry, any plugin gets that names it in its manifest: this is for the tenant owner. */
    @Test
    void theHostsRegistryDoesNotFindIt() {
        assertNull(IdentityFirstOwnerInviteeSetupCapabilityImpl.class.getAnnotation(Capability.class));
    }

    @Test
    void anAddressHasItsAccountWhateverItsStatusAndHoweverItIsWritten() throws SQLException {
        FirstOwnerInviteeIdentitySetupCapability owner = owner(mock(PlatformAdminRepository.class));
        DATABASE.execute("""
            DELETE FROM sys_identity;
            INSERT INTO sys_identity (id, username, email, status) VALUES
                (7, 'seven', 'Seven@example.invalid', 'ACTIVE'), (8, 'eight', 'eight@example.invalid', 'DISABLED'),
                (9, 'nine', 'nine@example.invalid', 'PENDING_SETUP')""");

        assertEquals(Optional.of(7L), owner.findIdentityId("seven@example.invalid"));
        assertEquals(Optional.of(8L), owner.findIdentityId(" EIGHT@example.invalid "));
        assertEquals(Optional.of(9L), owner.findIdentityId("nine@example.invalid"));
        assertEquals(Optional.empty(), owner.findIdentityId("nobody@example.invalid"));
    }

    private FirstOwnerInviteeIdentitySetupCapability owner(PlatformAdminRepository administrators) {
        return new IdentityFirstOwnerInviteeSetupCapabilityImpl(identities, administrators,
            mock(SetupTokenRepository.class), Optional.empty(), new SnowflakeIdGenerator(1),
            "https://id.example.test/auth/setup",
            new TransactionTemplateUnitOfWork(transactions, IdentityPostgres.LIMIT_SECONDS));
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackages = "io.brix.platform.identity.repository")
    @EntityScan(basePackages = "io.brix.platform.identity.entity")
    static class JpaConfig {
    }
}
