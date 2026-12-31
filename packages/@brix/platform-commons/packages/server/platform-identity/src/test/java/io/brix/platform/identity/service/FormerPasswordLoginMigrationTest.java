/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * V014 takes away the columns that the platform administrators' login with a password has left behind (identity-auth M1
 * slice 4, point 24), and nothing else. The passwords and the authenticator apps stay: an administrator may be an
 * employee of a tenant as well and sign in there with them, and this Owner cannot see who is.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
class FormerPasswordLoginMigrationTest {

    private static final String GONE = "email_verified, password_must_change, failed_login_count, locked_until";

    private final IdentityPostgres database = new IdentityPostgres();

    @BeforeEach
    void peopleOfTheVersionBefore() throws SQLException {
        database.migrate("13");
        database.execute("INSERT INTO sys_identity (id, username, email, password_hash, status, token_version,"
            + " mfa_enabled, mfa_secret_encrypted, mfa_bound_at, mfa_last_used_step, last_login_at, last_login_ip,"
            + " updated_at, " + GONE + ") SELECT id, name, name || '@example.invalid', 'hash', 'ACTIVE', 3, TRUE,"
            + " 'encrypted', now(), 41, now(), '203.0.113.9', now(), TRUE, TRUE, 5, now()"
            + " FROM (VALUES (1, 'administrator'), (2, 'employee')) AS people(id, name)");
        database.execute("INSERT INTO sys_platform_admin (id, identity_id, role, status, mfa_enabled)"
            + " VALUES (11, 1, 'PLATFORM_SUPER_ADMIN', 'ACTIVE', TRUE)");
    }

    @AfterEach
    void drop() throws SQLException {
        database.drop();
    }

    @Test
    void theColumnsAndIndexesThatNobodyUsesGoAndNothingElse() throws SQLException {
        String people = people();

        database.migrate();

        assertGone();
        assertEquals(people, people(), "a password or an authenticator app may be somebody's employee login");
    }

    /** Whoever comes after a migration that waits for its table waits, too: a login no longer than ten seconds. */
    @Test
    void itWaitsForTheTableAtMostTenSecondsAndRunsAgain() throws SQLException {
        String people = people();
        try (Connection other = database.connect(); Statement statement = other.createStatement()) {
            // A migration that waited for it for ever would find it gone after a minute, and fail the test.
            statement.execute("SET idle_in_transaction_session_timeout = '60s'");
            other.setAutoCommit(false);
            statement.execute("SELECT COUNT(*) FROM sys_identity");
            long started = System.nanoTime();

            FlywayException stopped = assertThrows(FlywayException.class, database::migrate);

            Duration waited = Duration.ofNanos(System.nanoTime() - started);
            assertTrue(stopped.getMessage().contains("55P03"), stopped.getMessage());
            assertTrue(waited.compareTo(Duration.ofSeconds(9)) >= 0 && waited.compareTo(Duration.ofSeconds(30)) < 0,
                "waited " + waited);
            other.rollback();
        }
        assertEquals("2", database.query("SELECT count(*) FROM sys_identity WHERE (" + GONE + ") IS NOT NULL"),
            "nothing has changed");

        database.migrate();

        assertGone();
        assertEquals(people, people());
    }

    /** Flyway notes a migration in a transaction of its own, after the migration's: a host can die between the two. */
    @Test
    void itRunsAgainWhereAHostDiedBeforeFlywayHadNotedIt() throws SQLException {
        database.migrate();
        String people = people();
        database.execute("DELETE FROM flyway_schema_history_platform_identity WHERE script LIKE 'V014%'");

        database.migrate();

        assertGone();
        assertEquals(people, people());
        assertEquals("true", database.query("SELECT CAST(success AS TEXT) FROM flyway_schema_history_platform_identity"
            + " WHERE script LIKE 'V014%'"));
    }

    private void assertGone() throws SQLException {
        assertEquals("id, username, email, password_hash, status, token_version, last_login_at, last_login_ip,"
            + " mfa_secret_encrypted, mfa_enabled, mfa_bound_at, created_at, updated_at, mfa_last_used_step",
            database.query("SELECT string_agg(column_name, ', ' ORDER BY ordinal_position)"
                + " FROM information_schema.columns WHERE table_schema = current_schema()"
                + " AND table_name = 'sys_identity'"));
        assertEquals("idx_sys_identity_email_lower, sys_identity_pkey, uk_sys_identity_email", database.query(
            "SELECT string_agg(indexname, ', ' ORDER BY indexname) FROM pg_indexes"
                + " WHERE schemaname = current_schema() AND tablename = 'sys_identity'"));
    }

    /** Each identity with everything that the migration has to leave as it is, and its grant. */
    private String people() throws SQLException {
        return database.query("SELECT string_agg(CAST(to_jsonb(i) - string_to_array('" + GONE + "', ', ') AS TEXT)"
            + " || coalesce(CAST(to_jsonb(a) AS TEXT), ''), ',' ORDER BY i.id)"
            + " FROM sys_identity i LEFT JOIN sys_platform_admin a ON a.identity_id = i.id");
    }
}
