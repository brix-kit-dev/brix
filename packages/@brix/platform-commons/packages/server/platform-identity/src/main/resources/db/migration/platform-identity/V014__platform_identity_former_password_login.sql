-- Identity-auth M1 slice 4, point 24 (super-admin 5.2.1, 3.2): columns that the platform administrators' login with a
-- password has left behind. That login is gone, and neither this version nor the one before it reads them.
--
-- email_verified, password_must_change, failed_login_count and locked_until go, the last one with its index. So does
-- the index of the status, which no query uses.
--
-- The administrators' old passwords and authenticator apps stay. Earlier versions let an administrator be an employee
-- of a tenant as well, who signs in there with them, and this Owner cannot see who is. The operators' runbook,
-- docs/ops/platform-administrators.md, has the statement that clears those of the others.
--
-- The version before runs on what is left. A version that still has the login with a password does not: go back to it
-- with a backup of the database.
--
-- A column goes behind the table's strongest lock. While this waits for it, so does every request with a token, because
-- it reads the table. So this gives up after 10 seconds, and the next start runs it again. With IF EXISTS it can also
-- run again where a host died after the change and before Flyway had noted it.

SET LOCAL lock_timeout = '10s';

ALTER TABLE sys_identity
    DROP COLUMN IF EXISTS email_verified,
    DROP COLUMN IF EXISTS password_must_change,
    DROP COLUMN IF EXISTS failed_login_count,
    DROP COLUMN IF EXISTS locked_until;

DROP INDEX IF EXISTS idx_sys_identity_status;
