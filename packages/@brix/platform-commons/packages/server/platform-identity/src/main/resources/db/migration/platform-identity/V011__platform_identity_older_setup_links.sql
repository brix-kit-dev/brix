-- Identity-auth M1 slice 4, point 14 (super-admin BRX-SA-BOOT-006): of the first administrators only the one who was
-- created last may set up, and nobody once the bootstrap is closed. The version before this one did not see to either
-- for the links that it sent. So this ends every link to a first setup that is there. Whoever still needs one gets it
-- from an operator.
--
-- It takes the table's EXCLUSIVE lock, and no other table's: link by link, it could wait for a setup that waits for it.
-- Setups wait until it commits. Waiting for the lock, it holds them up too, so it gives up after 10 seconds, and the
-- next start runs it again.
--
-- A host of the version before must not run beside this one while the bootstrap is open: it would send such links again.

SET LOCAL lock_timeout = '10s';
LOCK TABLE sys_setup_token IN EXCLUSIVE MODE;
UPDATE sys_setup_token
   SET used_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
 WHERE purpose = 'INITIAL_SETUP' AND used_at IS NULL;
