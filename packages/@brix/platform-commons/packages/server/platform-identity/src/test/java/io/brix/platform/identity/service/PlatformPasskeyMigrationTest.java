/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * V009 adds the tables of the platform administrators' passkeys and recovery codes and changes nothing that is there
 * (identity-auth M1 slice 4, point 2), so the version before it still runs on them.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
class PlatformPasskeyMigrationTest {

    private final IdentityPostgres database = new IdentityPostgres();

    @BeforeEach
    void anAdministratorOfAnEarlierVersion() throws SQLException {
        database.migrate("8");
        database.execute("INSERT INTO sys_identity (id, username, email, password_hash, status, token_version,"
            + " mfa_enabled, mfa_secret_encrypted, mfa_last_used_step, last_login_ip) VALUES (1, 'admin',"
            + " 'admin@example.invalid', 'hash', 'ACTIVE', 3, TRUE, 'encrypted', 41, '203.0.113.9')");
        database.execute("INSERT INTO sys_platform_admin (id, identity_id, role, status, mfa_enabled, notes)"
            + " VALUES (2, 1, 'PLATFORM_SUPER_ADMIN', 'ACTIVE', TRUE, 'the first')");
        database.execute("INSERT INTO sys_setup_token (id, identity_id, purpose, token_hash, expires_at)"
            + " VALUES (3, 1, 'INITIAL_SETUP', 'token-hash', TIMESTAMPTZ '2999-01-01 00:00:00+00')");
    }

    @AfterEach
    void drop() throws SQLException {
        database.drop();
    }

    @Test
    void whatIsThereStaysAsItIs() throws SQLException {
        String before = rows();

        database.migrate();

        assertEquals(before, rows());
        assertEquals("0 0 none", database.query("SELECT (SELECT count(*) FROM sys_platform_passkey) || ' '"
            + " || (SELECT count(*) FROM sys_platform_recovery_code) || ' '"
            + " || COALESCE((SELECT webauthn_user_handle FROM sys_platform_admin), 'none')"));
    }

    /** What the version before it writes: it does not know the new column. */
    @Test
    void theVersionBeforeItStillAddsAndRemovesAdministrators() throws SQLException {
        database.migrate();

        for (int id : new int[] {10, 20}) {
            database.execute("INSERT INTO sys_identity (id, username, email) VALUES (" + id + ", 'next', 'next-" + id
                + "@example.invalid')");
            database.execute("INSERT INTO sys_platform_admin (id, identity_id, role) VALUES (" + id + ", " + id
                + ", 'PLATFORM_SUPER_ADMIN')");
        }
        database.execute("INSERT INTO sys_platform_recovery_code (id, identity_id, code_hash, created_at)"
            + " VALUES (30, 10, 'hash', now())");
        database.execute("DELETE FROM sys_identity WHERE id = 10");

        assertEquals("2 0", database.query("SELECT (SELECT count(*) FROM sys_platform_admin) || ' '"
            + " || (SELECT count(*) FROM sys_platform_recovery_code)"));
    }

    /** The owner looks first; two requests at the same time are for the database to tell apart. */
    @Test
    void theDatabaseTakesNothingTwice() throws SQLException {
        database.migrate();
        database.execute("INSERT INTO sys_identity (id, username, email) VALUES (10, 'next', 'next@example.invalid')");
        database.execute("INSERT INTO sys_platform_admin (id, identity_id, role) VALUES (10, 10,"
            + " 'PLATFORM_SUPER_ADMIN')");
        String passkey = "INSERT INTO sys_platform_passkey (id, identity_id, credential_id, attestation_object,"
            + " transports, signature_count, backup_eligible, backed_up, label, created_at)"
            + " VALUES (%d, %d, 'credential', 'attestation', '', 0, FALSE, FALSE, 'Laptop', now())";
        String code = "INSERT INTO sys_platform_recovery_code (id, identity_id, code_hash, created_at)"
            + " VALUES (%d, %d, 'hash', now())";
        database.execute(passkey.formatted(20, 1));
        database.execute(code.formatted(30, 1));
        database.execute(code.formatted(31, 10));

        for (String again : new String[] {passkey.formatted(21, 1), passkey.formatted(21, 10), code.formatted(32, 1),
            "UPDATE sys_platform_admin SET webauthn_user_handle = 'handle'"}) {
            assertEquals("23505", assertThrows(SQLException.class, () -> database.execute(again)).getSQLState(), again);
        }
    }

    /** Every row as the version before knows it, without the columns that V009 added. */
    private String rows() throws SQLException {
        return database.query("SELECT (SELECT string_agg(CAST(to_jsonb(i) AS TEXT), ',') FROM sys_identity i)"
            + " || (SELECT string_agg(CAST(to_jsonb(a) - 'webauthn_user_handle' AS TEXT), ',')"
            + " FROM sys_platform_admin a)"
            + " || (SELECT string_agg(CAST(to_jsonb(t) AS TEXT), ',') FROM sys_setup_token t)");
    }
}
