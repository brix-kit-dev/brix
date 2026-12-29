-- Identity-auth M1 slice 4, point 16: two indexes of sys_identity that no query uses. Nobody looks an identity up by
-- whether its e-mail address was verified, or in the order of the last platform login. The version before this one runs
-- without them.
--
-- Nor does this version read the columns email_verified and password_must_change any more, or failed_login_count and
-- locked_until, which belonged to the platform administrators' login with a password. They stay, with what is in them,
-- for the version before.
--
-- Dropping an index takes the table's strongest lock for a moment. While this waits for it, so does every request with a
-- token, because it reads the table. So this gives up after 10 seconds, and the next start runs it again.

SET LOCAL lock_timeout = '10s';

DROP INDEX IF EXISTS idx_sys_identity_email_verified;
DROP INDEX IF EXISTS idx_sys_identity_last_login;
