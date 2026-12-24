-- Convergence list point 45x-13: hosts built before point 45c-1 (2026-12-19) set the status LOCKED when an identity's
-- platform login failed too often, with the end of that lock in locked_until. The lock is the platform login's alone
-- (root BRX-RS-SECURITY-014), and the version before this one read such an identity as ACTIVE. This writes what it
-- read: the platform login stays locked until locked_until, and every other entry is open. Only active identities were
-- ever locked so. One that is LOCKED without an end was locked by an operator's own SQL and stays so.
--
-- It takes the table's EXCLUSIVE lock, and no other table's: a login locks its identity's row before it writes it, and
-- a weaker lock would let the two wait for each other. Reading goes on. Changes of identities wait until it commits;
-- waiting for the lock, it holds them up too, so it waits no longer than 10 seconds: it then stops, and runs again at
-- the next start.
--
-- A host built before point 45c-1 must not run beside this version any more: it would lock whole identities again, and
-- nothing here releases them.

SET LOCAL lock_timeout = '10s';
LOCK TABLE sys_identity IN EXCLUSIVE MODE;
UPDATE sys_identity
   SET status = 'ACTIVE', updated_at = CURRENT_TIMESTAMP
 WHERE status = 'LOCKED' AND locked_until IS NOT NULL;
