-- Convergence list point 45o-1 (45n-3 review P5): platform_tenant_command_idempotency held the keys of a command store
-- the runtime no longer has, and nothing reads it. It has the name of the platform's command key table, so once
-- platform-tenant provides a command the runtime would adopt it, though its key and columns are not the platform's; the
-- platform creates that table itself then.
--
-- This takes that table's exclusive lock, and no other table's; nothing uses the table, so it waits no longer than 10
-- seconds for it.

SET LOCAL lock_timeout = '10s';
DROP TABLE platform_tenant_command_idempotency;
