/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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

import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.runtime.sdk.capability.SecretEncryptionCapability;
import io.runtime.sdk.capability.TotpCapability;

/**
 * RFC 6238 §5.2: a code of the staff login's second factor works once, also when it is sent twice at the same time.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.datasource.hikari.maximum-pool-size=10"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = TotpCodesTogetherTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
class TotpCodesTogetherTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();
    /** The right code of the time step 42. */
    private static final String CODE = "000042";

    @Autowired
    private IdentityRepository identities;

    @Autowired
    private PlatformAdminRepository administrators;

    @Autowired
    private PlatformTransactionManager transactions;

    private IdentityAccountCapabilityImpl owner;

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

    @BeforeEach
    void owner() {
        TotpCapability totp = mock(TotpCapability.class);
        when(totp.matchTimeStep("SECRET", CODE)).thenReturn(OptionalLong.of(42));
        SecretEncryptionCapability encryption = mock(SecretEncryptionCapability.class);
        when(encryption.decryptSecret("encrypted")).thenReturn("SECRET");
        owner = new IdentityAccountCapabilityImpl(identities, administrators, Optional.empty(),
            new TransactionTemplateUnitOfWork(transactions, IdentityPostgres.LIMIT_SECONDS),
            Optional.of(totp), Optional.of(encryption));
    }

    @Test
    void aCodeSentTwiceAtTheSameTimeIsAcceptedOnce() throws Exception {
        DATABASE.execute("INSERT INTO sys_identity (id, username, email, password_hash, status, mfa_enabled,"
            + " mfa_secret_encrypted, mfa_last_used_step) VALUES (7, 'staff', 'staff@example.invalid', 'hash', 'ACTIVE',"
            + " TRUE, 'encrypted', 41)");
        Callable<Boolean> login = () -> owner.verifyTotp(7L, CODE);

        assertEquals(List.of(true, false), DATABASE.together(7, List.of(login, login)));

        assertEquals("42", DATABASE.query("SELECT CAST(mfa_last_used_step AS TEXT) FROM sys_identity WHERE id = 7"));
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = IdentityRepository.class)
    @EntityScan(basePackages = "io.brix.platform.identity.entity")
    static class JpaConfig {
    }
}
