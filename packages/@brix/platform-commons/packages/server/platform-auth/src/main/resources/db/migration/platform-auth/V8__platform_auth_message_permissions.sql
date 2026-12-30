-- The two permissions of the platform console's message page (super-admin §3.3, §4, BRX-SA-OWNER-006): to see where the
-- messages between modules went, and to see what one of them says. The super administrator, the one platform role there
-- is, gets both; they are two, so that a role which looks after the operation can do without the second.
--
-- A platform token carries the catalog of the code that issues it, so a host from before this migration leaves them out.

INSERT INTO auth_permission (id, code, name, description, module, type, status, sort_order,
                             tenant_id, created_at, updated_at, deleted)
VALUES
    ('perm-platform-message-read', 'platform:message:read', 'View messages',
     'See which messages the modules sent each other and how far each has come, without what it says.',
     'platform-admin', 'BUTTON', 'ACTIVE', 31, 'PLATFORM', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, FALSE),
    ('perm-platform-message-read-payload', 'platform:message:read-payload', 'View what a message says',
     'See the payload of one message at a time, without its sensitive values.',
     'platform-admin', 'BUTTON', 'ACTIVE', 32, 'PLATFORM', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, FALSE)
ON CONFLICT (code, tenant_id) DO UPDATE SET
    name = EXCLUDED.name,
    description = EXCLUDED.description,
    module = EXCLUDED.module,
    type = EXCLUDED.type,
    status = EXCLUDED.status,
    sort_order = EXCLUDED.sort_order,
    deleted = FALSE,
    updated_at = CURRENT_TIMESTAMP;

INSERT INTO auth_role_permission (id, role_id, permission_id, tenant_id, created_at, updated_at, deleted)
SELECT CONCAT('rp-platform-super-admin-', p.id), 'role-platform-super-admin', p.id,
       'PLATFORM', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, FALSE
FROM auth_permission p
WHERE p.tenant_id = 'PLATFORM'
  AND p.deleted = FALSE
  AND p.code IN ('platform:message:read', 'platform:message:read-payload')
ON CONFLICT (role_id, permission_id, tenant_id) DO UPDATE SET
    updated_at = CURRENT_TIMESTAMP,
    deleted = FALSE;
