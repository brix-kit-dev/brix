package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Convergence list point 45x-13: versions before point 45c-1 locked an identity as a whole when its platform login had
 * failed too often. V008 makes such an identity active and leaves the lock to its platform login; an operator's own
 * lock stays.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
class OlderLoginLockMigrationTest {

    private static final String BEFORE = "1 LOCKED 3 5 2999, 2 LOCKED 4 5 2026, 3 LOCKED 2 0 -, 4 ACTIVE 2 5 2999,"
        + " 5 PENDING_SETUP 1 0 -, 6 DISABLED 9 5 2026";
    private static final String AFTER = "1 ACTIVE 3 5 2999, 2 ACTIVE 4 5 2026, 3 LOCKED 2 0 -, 4 ACTIVE 2 5 2999,"
        + " 5 PENDING_SETUP 1 0 -, 6 DISABLED 9 5 2026";

    /** For a session that holds its transaction open: a migration that waits for it for ever fails the test then. */
    private static final String ENDS_AFTER_A_MINUTE = "SET idle_in_transaction_session_timeout = '60s'";

    private final IdentityPostgres database = new IdentityPostgres();

    @BeforeEach
    void identitiesOfAnEarlierVersion() throws SQLException {
        database.migrate("7");
        database.execute("INSERT INTO sys_identity"
            + " (id, username, email, status, token_version, failed_login_count, locked_until) VALUES"
            + " (1, 'a', 'locked-now@example.invalid', 'LOCKED', 3, 5, TIMESTAMPTZ '2999-01-01 00:00:00+00'),"
            + " (2, 'b', 'locked-once@example.invalid', 'LOCKED', 4, 5, TIMESTAMPTZ '2026-01-01 00:00:00+00'),"
            + " (3, 'c', 'by-an-operator@example.invalid', 'LOCKED', 2, 0, NULL),"
            + " (4, 'd', 'login-locked@example.invalid', 'ACTIVE', 2, 5, TIMESTAMPTZ '2999-01-01 00:00:00+00'),"
            + " (5, 'e', 'invited@example.invalid', 'PENDING_SETUP', 1, 0, NULL),"
            + " (6, 'f', 'gone@example.invalid', 'DISABLED', 9, 5, TIMESTAMPTZ '2026-01-01 00:00:00+00')");
        assertEquals(BEFORE, identities());
    }

    @AfterEach
    void drop() throws SQLException {
        database.drop();
    }

    @Test
    void anIdentityThatFailedLoginsLockedAsAWholeIsActiveAndOnlyItsPlatformLoginStaysLocked() throws SQLException {
        // A backup, or a query under way, does not hold the migration up, nor it them.
        try (Connection reading = database.connect(); Statement statement = reading.createStatement()) {
            statement.execute(ENDS_AFTER_A_MINUTE);
            reading.setAutoCommit(false);
            statement.execute("SELECT COUNT(*) FROM sys_identity");

            database.migrate("8");

            reading.rollback();
        }

        assertEquals(AFTER, identities());
        assertEquals("1, 2", database.query("SELECT string_agg(CAST(id AS TEXT), ', ' ORDER BY id) FROM sys_identity"
            + " WHERE updated_at IS NOT NULL"), "the identities it has changed say when");
    }

    @Test
    void aLoginThatHasLockedItsRowWritesItWhileTheMigrationWaits() throws Exception {
        // It locks its identity's row before it writes it. A lock that let the first through and not the second would
        // leave the login and the migration waiting for each other.
        try (Connection login = database.connect(); Statement statement = login.createStatement()) {
            login.setAutoCommit(false);
            statement.execute("SELECT id FROM sys_identity WHERE id = 1 FOR UPDATE");
            CompletableFuture<Void> migration = CompletableFuture.runAsync(() -> database.migrate("8"));
            database.awaitSessionsWaitingForALock(1);

            statement.execute("UPDATE sys_identity SET failed_login_count = 6 WHERE id = 1");
            login.commit();

            migration.get(IdentityPostgres.LIMIT_SECONDS, TimeUnit.SECONDS);
        }

        assertEquals(AFTER.replace("1 ACTIVE 3 5", "1 ACTIVE 3 6"), identities());
    }

    @Test
    void theMigrationWaitsForALoginThatIsUnderWayAtMostTenSeconds() throws SQLException {
        try (Connection login = database.connect(); Statement statement = login.createStatement()) {
            statement.execute(ENDS_AFTER_A_MINUTE);
            login.setAutoCommit(false);
            statement.execute("SELECT id FROM sys_identity WHERE id = 4 FOR UPDATE");
            long started = System.nanoTime();

            FlywayException stopped = assertThrows(FlywayException.class, () -> database.migrate("8"));

            Duration waited = Duration.ofNanos(System.nanoTime() - started);
            assertTrue(stopped.getMessage().contains("55P03"), stopped.getMessage());
            assertTrue(waited.compareTo(Duration.ofSeconds(9)) >= 0 && waited.compareTo(Duration.ofSeconds(30)) < 0,
                "waited " + waited);
            login.rollback();
        }
        assertEquals(BEFORE, identities(), "nothing has changed");

        database.migrate("8");

        assertEquals(AFTER, identities());
    }

    /** Each identity: its id, status, token version, failed logins and the year its platform login's lock ends. */
    private String identities() throws SQLException {
        return database.query("SELECT string_agg(concat_ws(' ', id, status, token_version, failed_login_count,"
            + " COALESCE(to_char(locked_until AT TIME ZONE 'UTC', 'YYYY'), '-')), ', ' ORDER BY id) FROM sys_identity");
    }
}
