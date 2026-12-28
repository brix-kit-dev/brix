-- Identity-auth M1 slice 4, point 8 (RFC-023; identity-auth BRX-IA-RECOVERY-001): a setup link that a platform
-- administrator asked for with a recovery code asks for the same code again. So it keeps the hash of that code, which is
-- the SHA-256 in base64url as in sys_platform_recovery_code; any other link has none.
--
-- This only adds a column that may be empty: nothing is rewritten, and the version before it makes its links as it did.
-- While this waits for the table's lock it holds setups up, so it gives up after 10 seconds, and the next start runs it
-- again.

SET LOCAL lock_timeout = '10s';

ALTER TABLE sys_setup_token
    ADD COLUMN recovery_code_hash VARCHAR(43);
