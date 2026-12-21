-- Convergence list point 45o-1 (review item M4; root BRX-RS-MESSAGE-023, MESSAGE-026): platform-tenant's inbox gets the
-- columns, keys, checks and indexes of the inbox the platform's migration V1 creates (runtime-orchestrator
-- META-INF/brix/messaging/postgresql), in the same order, which the runtime assumes when it adopts it at that version.
--
-- The runtime writes every column, so no column keeps a default; the index on the tenant and the table's comment, which
-- the platform's inbox does not have, go.
--
-- This takes the inbox's exclusive lock, and no other table's, though it reads no row; the deliveries of hosts still
-- running wait until it commits. Waiting for the lock, it holds them up too, so it waits no longer than 10 seconds: it
-- then stops, and runs again at the next start.

SET LOCAL lock_timeout = '10s';
LOCK TABLE platform_tenant_inbox IN ACCESS EXCLUSIVE MODE;

ALTER TABLE platform_tenant_inbox
    ALTER COLUMN message_kind DROP DEFAULT,
    ALTER COLUMN schema_version DROP DEFAULT,
    ALTER COLUMN status DROP DEFAULT,
    ALTER COLUMN processed_at DROP DEFAULT,
    ALTER COLUMN created_at DROP DEFAULT;
DROP INDEX idx_platform_tenant_inbox_tenant;
COMMENT ON TABLE platform_tenant_inbox IS NULL;
