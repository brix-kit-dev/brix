-- Identity-auth M1 slice 4, point 19: each sign-in of staff and each invitation looks a person up by their address,
-- in upper or lower case alike, and the index of the unique constraint is of no use for that: the whole table was read.
--
-- Making an index keeps writes to the table waiting, not reads. This gives up after 10 seconds if it has to wait for
-- the table itself, and the next start runs it again.

SET LOCAL lock_timeout = '10s';

CREATE INDEX IF NOT EXISTS idx_sys_identity_email_lower ON sys_identity (LOWER(email));
