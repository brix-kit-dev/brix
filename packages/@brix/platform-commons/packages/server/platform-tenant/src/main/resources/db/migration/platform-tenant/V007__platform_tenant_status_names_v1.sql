-- Multi-tenant list 1, point 2: a tenant's status has the names of the multi-tenant blueprint (§1.2), in the code and
-- here. Up to version 6 the code called a tenant out of use SUSPENDED and a deleted one TERMINATED, and this table took
-- any name; a row with a name the code does not know cannot be read, and the query that meets it fails.
--
-- A tenant that an earlier version or an operator took out of use gets the new name. A row with a name that is neither
-- an older nor a new one stops this migration, which names the first 20, until an operator corrects them.
--
-- This takes the exclusive lock of sys_tenant, and no other table's, and reads every row. Every login and every call of
-- a member reads that table, so those on hosts still running wait until it commits. Waiting for the lock, it holds them
-- up too, so it waits no longer than 10 seconds: it then stops, and runs again at the next start.
--
-- The version before this one runs on this table, but it cannot read the new names: with a tenant out of use, its list
-- of tenants and the login of that tenant's people fail. Put such tenants back into use before going back to it.

SET LOCAL lock_timeout = '10s';
LOCK TABLE sys_tenant IN ACCESS EXCLUSIVE MODE;

UPDATE sys_tenant
   SET status = CASE status WHEN 'SUSPENDED' THEN 'DISABLED' ELSE 'DELETED' END
 WHERE status IN ('SUSPENDED', 'TERMINATED');

DO $$
DECLARE
    refused BIGINT;
    first_rows TEXT;
BEGIN
    SELECT count(*) INTO refused
      FROM sys_tenant
     WHERE status NOT IN ('PENDING_ACTIVATION', 'TRIAL', 'ACTIVE', 'DISABLED', 'ARCHIVED', 'DELETED');
    IF refused > 0 THEN
        SELECT string_agg(id || ' ' || quote_literal(status), ', ' ORDER BY id) INTO first_rows
          FROM (SELECT id, status
                  FROM sys_tenant
                 WHERE status NOT IN ('PENDING_ACTIVATION', 'TRIAL', 'ACTIVE', 'DISABLED', 'ARCHIVED', 'DELETED')
                 ORDER BY id
                 LIMIT 20) refused_rows;
        RAISE EXCEPTION '% has % rows with a status that no tenant can have, the first: %',
            'sys_tenant', refused, first_rows
            USING HINT = 'Set each to DISABLED if the tenant is out of use, or to the status it should have.';
    END IF;
END $$;

ALTER TABLE sys_tenant ADD CONSTRAINT chk_tenant_status
    CHECK (status IN ('PENDING_ACTIVATION', 'TRIAL', 'ACTIVE', 'DISABLED', 'ARCHIVED', 'DELETED'));
