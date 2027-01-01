-- Multi-tenant list 1, point 5 (§5.5, §5.7): from here on a tenant's own staff invites people, too. What an invitation
-- is for says who has sent it and which role it may give, and an address has one open invitation of a tenant's staff.
--
-- The version before writes the invitations of first owners alone, which a platform administrator sends and which give
-- the role of an owner, so nothing that it has written is in the way. Rows that somebody has written by hand may be:
-- this migration then stops and names the first 20, until an operator corrects them, and nothing has changed.
--
-- This takes the exclusive lock of sys_tenant_invitation and reads every row. Whatever reads or writes an invitation on
-- a host still running waits until it commits, and nothing else does. It waits no longer than 10 seconds for the lock
-- itself: it then stops, and runs again at the next start.
--
-- The version before runs on this table. It accepts no invitation of a tenant's own staff: to its sign-in page such a
-- link is one that does not work. The row stays as it is.

SET LOCAL lock_timeout = '10s';
LOCK TABLE sys_tenant_invitation IN ACCESS EXCLUSIVE MODE;

DO $$
DECLARE
    refused BIGINT;
    first_rows TEXT;
BEGIN
    SELECT count(*), string_agg(id::text, ', ' ORDER BY id) FILTER (WHERE place <= 20) INTO refused, first_rows
      FROM (SELECT id, row_number() OVER (ORDER BY id) AS place
              FROM sys_tenant_invitation
             WHERE NOT ((invitation_purpose = 'FIRST_OWNER' AND inviter_type = 'PLATFORM_ADMIN'
                         AND target_role = 'OWNER')
                     OR (invitation_purpose = 'TENANT_MEMBER' AND inviter_type = 'TENANT_MEMBER'))) mixed;
    IF refused > 0 THEN
        RAISE EXCEPTION '% has % rows whose purpose does not go with the inviter or the role, the first: %',
            'sys_tenant_invitation', refused, first_rows
            USING HINT = 'A platform administrator invites a first owner, and a member invites a member. '
                'Correct these columns, or delete the row.';
    END IF;

    SELECT count(*), string_agg(id::text, ', ' ORDER BY id) FILTER (WHERE place <= 20) INTO refused, first_rows
      FROM (SELECT id, row_number() OVER (ORDER BY id) AS place
              FROM (SELECT id, count(*) OVER (PARTITION BY tenant_id, invitee_email) AS of_the_address
                      FROM sys_tenant_invitation
                     WHERE invitation_purpose = 'TENANT_MEMBER' AND status = 'PENDING'
                       AND invitee_email IS NOT NULL) open_ones
             WHERE of_the_address > 1) repeated;
    IF refused > 0 THEN
        RAISE EXCEPTION '% has % rows that are open beside another one of the same tenant and address, the first: %',
            'sys_tenant_invitation', refused, first_rows
            USING HINT = 'Set all but one of each address to REVOKED.';
    END IF;
END $$;

-- Which reference goes with which inviter, chk_invite_inviter_scope of version 1 says.
ALTER TABLE sys_tenant_invitation ADD CONSTRAINT chk_invite_actor CHECK (
    (invitation_purpose = 'FIRST_OWNER' AND inviter_type = 'PLATFORM_ADMIN' AND target_role = 'OWNER')
 OR (invitation_purpose = 'TENANT_MEMBER' AND inviter_type = 'TENANT_MEMBER')
);

CREATE UNIQUE INDEX uk_invite_member_pending ON sys_tenant_invitation (tenant_id, invitee_email)
    WHERE invitation_purpose = 'TENANT_MEMBER' AND status = 'PENDING';
