-- Convergence list point 45o-1 (review item M4; root BRX-RS-MESSAGE-023, MESSAGE-026): platform-identity's outbox gets
-- the columns, keys, checks and indexes of the outbox the platform's migration V1 creates (runtime-orchestrator
-- META-INF/brix/messaging/postgresql), which the runtime assumes when it adopts it at that version. Only the order of
-- the columns stays: seq comes last here, second in the platform's; nothing reads or writes the outbox by position.
--
-- The runtime writes every column, so no column keeps a default. The scope is TENANT or PLATFORM and the reliability
-- CRITICAL or STANDARD, as the runtime writes them: a row with another one, which the runtime never wrote, stops this
-- migration, which names the first 20, until an operator corrects or deletes them. The primary key takes the platform's
-- name; the index on the claim, which the platform's outbox does not have, goes.
--
-- This takes the outbox's exclusive lock, and no other table's, and reads every row; the messages of hosts still
-- running wait until it commits. Waiting for the lock, it holds them up too, so it waits no longer than 10 seconds: it
-- then stops, and runs again at the next start.

SET LOCAL lock_timeout = '10s';
LOCK TABLE platform_identity_outbox IN ACCESS EXCLUSIVE MODE;

DO $$
DECLARE
    refused BIGINT;
    first_ids TEXT;
BEGIN
    SELECT count(*) INTO refused
      FROM platform_identity_outbox
     WHERE scope NOT IN ('TENANT', 'PLATFORM') OR reliability NOT IN ('CRITICAL', 'STANDARD');
    IF refused > 0 THEN
        SELECT string_agg(message_id, ', ' ORDER BY message_id) INTO first_ids
          FROM (SELECT message_id
                  FROM platform_identity_outbox
                 WHERE scope NOT IN ('TENANT', 'PLATFORM') OR reliability NOT IN ('CRITICAL', 'STANDARD')
                 ORDER BY message_id
                 LIMIT 20) refused_rows;
        RAISE EXCEPTION '% has % rows whose scope or reliability the runtime never writes, the first: %',
            'platform_identity_outbox', refused, first_ids
            USING HINT = 'Correct or delete them; a discarded row stays until the retention deletes it.';
    END IF;
END $$;

ALTER TABLE platform_identity_outbox
    ALTER COLUMN message_kind DROP DEFAULT,
    ALTER COLUMN schema_version DROP DEFAULT,
    ALTER COLUMN reliability DROP DEFAULT,
    ALTER COLUMN producer_plugin_id DROP DEFAULT,
    ALTER COLUMN scope DROP DEFAULT,
    ALTER COLUMN status DROP DEFAULT,
    ALTER COLUMN occurred_at DROP DEFAULT,
    ALTER COLUMN available_at DROP DEFAULT,
    ALTER COLUMN created_at DROP DEFAULT,
    DROP CONSTRAINT chk_platform_identity_outbox_scope,
    ADD CONSTRAINT chk_platform_identity_outbox_scope CHECK (
        (scope = 'TENANT' AND tenant_id IS NOT NULL)
        OR (scope = 'PLATFORM' AND tenant_id IS NULL)
    ),
    ADD CONSTRAINT chk_platform_identity_outbox_reliability CHECK (reliability IN ('CRITICAL', 'STANDARD'));
ALTER TABLE platform_identity_outbox RENAME CONSTRAINT platform_identity_outbox_pkey TO pk_platform_identity_outbox;
DROP INDEX idx_platform_identity_outbox_claim;
