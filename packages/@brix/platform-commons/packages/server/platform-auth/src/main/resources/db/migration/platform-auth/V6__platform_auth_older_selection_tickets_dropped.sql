-- Convergence list point 45q-4: the older password login kept its context selection tickets in this table. Its
-- code went with point 45q-3, and nothing has read or written the table since; the hosted login keeps its tickets in
-- records of its own. What the table still holds goes with it: no host takes it.
--
-- This takes the table's exclusive lock, and no other table's; nothing uses the table, so it waits no longer than 10
-- seconds for it. With IF EXISTS it can run again where a host died after the drop and before Flyway had noted it.
--
-- A host from before point 45q-3 checks at start that the table is there, so it does not start on this database any
-- more.

SET LOCAL lock_timeout = '10s';
DROP TABLE IF EXISTS auth_context_selection_ticket;
