# Platform Administrators Who Cannot Sign In

For the operators of a host. Platform administrators sign in with a passkey: there is no password to reset and no lock
to wait for. The rules are in the identity-auth blueprint (`BRX-IA-RECOVERY-001`); how to give an operator a key is in
the [deployment guide](../../website/docs/guides/deployment.md#who-may-change-something).

## Which Way

| The administrator still has | Do this |
|-----------------------------|---------|
| a passkey that works | Nothing. They sign in and register another one at `/auth/platform/account`. |
| a recovery code and their mailbox | Nothing. The login page leads them to a new setup. |
| their mailbox only, or has never finished their setup | Send a setup link, see below. |
| not even their mailbox | Register their new mail address first, then send a setup link. |
| everything, but got a mail with a setup link that they never asked for | See [below](#when-they-did-not-ask-for-it). |

## Send a Setup Link

1. **Make sure of the person.** Whoever opens the link becomes the administrator. So ask them face to face, or call them
   at a number you already had, and never rely on a mail. Two things have to be true: they want to be set up again, and
   nobody else reads the mailbox that is registered for them.
2. **Have the link sent**, with your own key, on the management port:

   ```bash
   curl -u alice -H 'Content-Type: application/json' http://localhost:9081/actuator/platformsetup \
     -d '{"email": "admin@example.com", "reason": "lost the phone, ticket 4711", "confirmation": "met in person"}'
   ```

   `reason` and `confirmation` go into the audit, which keeps them for good: one line each, at most 200 characters.
   Write the number of a ticket and how you made sure of the person, but no names, telephone numbers, mail addresses or
   links. Everything belongs into the body, as above, and nothing into the address of the call: access logs keep
   addresses, and what stands there takes the place of what the body says.

   With Docker Compose, call it from a container that has `curl`:
   `docker compose exec kafka curl -u alice … http://app:9081/actuator/platformsetup`.
3. **Read the answer.**

   | Answer | Meaning |
   |--------|---------|
   | `200` `{"sent":true,…}` | The mail is on its way. Nobody but the administrator sees the link, you neither. |
   | `400` | Something is missing or cannot go into the audit; the message says what. |
   | `401` | Without a key, with a wrong one, or the host knows no operators. |
   | `404` `PLATFORM_ADMIN_NOT_FOUND` | Nobody with this mail address may set up. The log says why: `setup link refused … reason=` and then `identity-unknown`, `identity-not-active` or `grant-not-active`. |
   | `404` without that code | The host does not open the endpoint: `platformsetup` has to be in `management.endpoints.web.exposure.include`, and `management.endpoint.platformsetup.access` has to be `unrestricted`. |
   | `429` `PLATFORM_SETUP_BUSY` | Two others are being sent just now. Call again in a minute. |
   | `503` | It did not work out, and the log says why. When it names a setting or the mail server, put that right first. Then call again. A mail may have gone out all the same, so tell the administrator that only the newest one counts. |

   The answer has a `traceId`. The platform audit has the request under the same number, and each line of the log that
   belongs to it begins with the number in brackets, after the time and the thread.

The link works for 12 hours, once, and takes the place of every setup link sent before. Until the administrator has
completed the setup, their passkeys and recovery codes work as before. Then those stop working, and the sessions they
opened end within 15 minutes.

One thing to tell them: a device or password manager that still holds the old passkey replaces it as soon as they
register there, before the setup is completed. So they should do the setup in one go.

## When They Did Not Ask for It

The mail tells an administrator to call you at once when they did not ask for a link. Then:

1. **Make the link void:**

   ```sql
   BEGIN;
   SELECT id, username, email, status FROM sys_identity WHERE lower(email) = lower('admin@example.com') FOR UPDATE;
   UPDATE sys_setup_token SET used_at = now(), updated_at = now() WHERE identity_id = <id> AND used_at IS NULL
     AND purpose IN ('INITIAL_SETUP', 'RECOVERY_CODE', 'OPERATOR_RESET');
   COMMIT;
   ```

2. **[Look up](#look-it-up) who had it sent**, and whether there is a `SETUP_TOKEN_USED` after it that the administrator
   knows nothing of. If so, somebody else is an administrator now:
   [keep them out](#keep-an-administrator-out-and-let-them-back-in) at once, with their passkeys and codes deleted.
3. **Ask the operator whose name is there.** If it was not them either, somebody else has their key. Take the key away:
   the [deployment guide](../../website/docs/guides/deployment.md#who-may-change-something) says how.

A link with the reason `recovery-code` was sent by somebody who has one of the administrator's recovery codes. Then the
administrator makes new codes at `/auth/platform/account`.

A link with the reason `initial-setup` is for a new administrator, whom the one in `operator_identity_id` has added; it
is empty for the first administrator of a host. Ask that one. If it was not them, somebody else is signed in as them:
[keep them out](#keep-an-administrator-out-and-let-them-back-in) at once, and everybody who was added in their name.

## The Mailbox Is Lost Too

Register the new address in the database, then send the link. Make sure of the person twice as carefully: this and an
operator's key are all it takes to become an administrator, so let a second operator look on.

```sql
BEGIN;
SELECT id, username, email, status FROM sys_identity
  WHERE lower(email) IN (lower('old@example.com'), lower('new@example.com')) FOR UPDATE;
UPDATE sys_identity SET email = lower('new@example.com'), updated_at = now() WHERE id = <id>;
UPDATE sys_setup_token SET used_at = now(), updated_at = now() WHERE identity_id = <id> AND used_at IS NULL
  AND purpose IN ('INITIAL_SETUP', 'RECOVERY_CODE', 'OPERATOR_RESET');
COMMIT;
```

The `SELECT` has to find one row. If it finds two, the new address belongs to another account already: `ROLLBACK`, and
ask the person for a different address. The last `UPDATE` is for a link that may still lie in the lost mailbox.

## Keep an Administrator Out, and Let Them Back In

Do this when somebody else may have their passkey or their mailbox, or when they have left.

```sql
BEGIN;
SELECT id, username, email, status FROM sys_identity WHERE lower(email) = lower('admin@example.com') FOR UPDATE;
UPDATE sys_identity SET status = 'DISABLED', token_version = token_version + 1, updated_at = now() WHERE id = <id>;
UPDATE sys_setup_token SET used_at = now(), updated_at = now() WHERE identity_id = <id> AND used_at IS NULL;
COMMIT;
```

- They are out at once, everywhere. Setup links that are still in a mailbox are void.
- If somebody else may have a passkey or a recovery code of theirs, delete them all before the `COMMIT`:

  ```sql
  DELETE FROM sys_platform_passkey WHERE identity_id = <id>;
  DELETE FROM sys_platform_recovery_code WHERE identity_id = <id>;
  ```

- If somebody else was signed in as them, look whom they have added meanwhile, and who was added by those. Keep each of
  them out, too, whom nobody else knows:

  ```sql
  WITH RECURSIVE added AS (
    SELECT identity_id FROM sys_platform_admin WHERE created_by = <id>
    UNION
    SELECT a.identity_id FROM sys_platform_admin a JOIN added ON a.created_by = added.identity_id
  )
  SELECT i.id, i.username, i.email, i.status, a.status AS platform, a.created_by, a.created_at
    FROM sys_platform_admin a JOIN added ON added.identity_id = a.identity_id JOIN sys_identity i ON i.id = a.identity_id
    ORDER BY a.created_at;
  ```

- To take only the platform away, leave `sys_identity` as it is and change their grant instead. Then their platform
  session ends within 15 minutes. From then on they can be invited to a tenant under the same mail address, which an
  active administrator cannot. If the account lacks a password or an authenticator app, they first get a mail to set
  both up. An account from the time when administrators signed in with these has both, and they are the employee login:

  ```sql
  BEGIN;
  SELECT id, username, email, status FROM sys_identity WHERE lower(email) = lower('admin@example.com') FOR UPDATE;
  UPDATE sys_platform_admin SET status = 'REVOKED', revoked_at = now(), revoke_reason = '<why>', updated_at = now()
    WHERE identity_id = <id>;
  UPDATE sys_setup_token SET used_at = now(), updated_at = now() WHERE identity_id = <id> AND used_at IS NULL
    AND purpose IN ('INITIAL_SETUP', 'RECOVERY_CODE', 'OPERATOR_RESET');
  COMMIT;
  ```

- Before you disable the only administrator who can sign in, make sure that another one can.

To let them back in, undo the one that you did, and only that one. If you deleted their passkeys, send them a setup link
afterwards.

- After `DISABLED`. Put back the status that the `SELECT` showed then: it is `PENDING_SETUP` for somebody who never
  finished their first setup.

  ```sql
  BEGIN;
  SELECT id, username, email, status FROM sys_identity WHERE lower(email) = lower('admin@example.com') FOR UPDATE;
  UPDATE sys_identity SET status = 'ACTIVE', updated_at = now() WHERE id = <id> AND status = 'DISABLED';
  COMMIT;
  ```

- After `REVOKED`, as long as they belong to no tenant: an administrator belongs to none. Keep the order. The first
  `UPDATE` ends the invitations that still wait for them; somebody else can be invited instead. If the last one says
  `UPDATE 0`, nothing was given back: `ROLLBACK`, and look why. Either `<id>` is not theirs, or their grant is not
  `REVOKED`, or they have joined a tenant since then. In that last case they need a second account with another mail
  address for the platform, which [another administrator](../../website/docs/guides/deployment.md#another-administrator)
  adds. After the `COMMIT`, the query below must not find them.

  ```sql
  BEGIN;
  UPDATE sys_tenant_invitation SET status = 'REVOKED', revoked_at = now(), updated_at = now()
    WHERE lower(invitee_email) = lower('admin@example.com') AND status = 'PENDING';
  SELECT id, username, email, status FROM sys_identity WHERE lower(email) = lower('admin@example.com') FOR UPDATE;
  UPDATE sys_platform_admin SET status = 'ACTIVE', revoked_at = NULL, revoke_reason = NULL, updated_at = now()
    WHERE identity_id = <id> AND status = 'REVOKED'
      AND NOT EXISTS (SELECT 1 FROM sys_tenant_member WHERE identity_id = <id> AND status <> 'REVOKED');
  COMMIT; -- only after UPDATE 1
  ```

These changes are not in the platform audit. Write down who made them, when and why, for example in the ticket.

Earlier versions let an administrator join a tenant. This finds whoever did; nothing else tells you. They should keep
only what they need. Take the platform away as above only if another administrator can sign in: as long as somebody
belongs to a tenant, nothing here gives it back to them. If there is no other, let them
[add one](../../website/docs/guides/deployment.md#another-administrator) first.

```sql
SELECT i.id, i.email, m.tenant_id, m.member_type, m.status FROM sys_platform_admin a
  JOIN sys_identity i ON i.id = a.identity_id JOIN sys_tenant_member m ON m.identity_id = a.identity_id
  WHERE a.status = 'ACTIVE' AND m.status <> 'REVOKED';
```

## Look It Up

```sql
SELECT created_at, action, operator_identity_id, resource_id, reason_code, error_code, context
  FROM sys_platform_audit_log
  WHERE action IN ('SETUP_TOKEN_ISSUED', 'SETUP_TOKEN_USED')
    AND reason_code IS DISTINCT FROM 'tenant-first-owner-setup' -- the setup of an employee login
  ORDER BY created_at DESC LIMIT 20;
```

A link that an operator had sent has the reason `operator-reset`, and `context` names the operator, their reason and how
they made sure of the person. With an `error_code` it is a request that was refused, and no link was sent. The link of a
new administrator has the reason `initial-setup`, and `operator_identity_id` is the administrator who added them. The
administrator also gets a mail when a setup is completed.

Both are rare enough for an alarm each time, and nobody else tells the other administrators of a new one. In Prometheus
the mails are counted as `brix_notification_sends_seconds_count`, with the `template` `platform.admin.setup.operator` or
`platform.admin.setup.initial`.
