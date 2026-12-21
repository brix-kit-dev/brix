-- Brix canonical messaging tables, platform schema v5 (root BRX-RS-MESSAGE-014 item 2; convergence list point
-- 45n-3): every key keeps the request fingerprint of the command that took it, for the reference DCP (PostgreSQL).
--
-- The platform applies this migration after V2, for every Owner whose manifest provides a command. An applied
-- migration is never edited.

-- A key taken before V2 has no fingerprint, and none can be made for it, since the record keeps no payload
-- (MESSAGE-014 item 5). This migration then stops and changes nothing. The retention of a running host deletes such
-- keys once they are older than the inbox retention (30 days by default); deleting one sooner lets a repeated command
-- with its key run again.
--
-- SET NOT NULL takes the table's exclusive lock and reads every key; the commands of hosts still running wait until it
-- commits. Waiting for that lock, it holds up those commands too, so it waits no longer than 10 seconds: it then stops,
-- and runs again at the next start.
SET LOCAL lock_timeout = '10s';
ALTER TABLE {{storageId}}_command_idempotency ALTER COLUMN request_fingerprint SET NOT NULL;
