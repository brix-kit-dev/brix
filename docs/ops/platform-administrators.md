# Platform Administrators Who Cannot Sign In

For the operators of a host. Platform administrators sign in with a passkey: there is no password to reset and no lock
to wait for. The rules are in the identity-auth blueprint (`BRX-IA-RECOVERY-001`); how to give an operator a key is in
the [deployment guide](../../website/docs/guides/deployment.md#who-may-change-something).

## Which Way

| The administrator still has | Do this |
|-----------------------------|---------|
| a passkey that works | Nothing. They sign in and register another one at `/auth/platform/account`. |
| a recovery code and their mailbox | Nothing. The login page leads them to a new setup. |
| their mailbox only, or has never finished their setup | [Another administrator](#let-another-administrator-do-it) resets them. If there is no other who can sign in, send a setup link, see below. |
| not even their mailbox | Register their new mail address first, then send a setup link. |
| everything, but got a mail with a setup link that they never asked for | See [below](#when-they-did-not-ask-for-it). |
| nothing to do here any more, or is not to be trusted | [Another administrator](#let-another-administrator-do-it) revokes them. |

## Let Another Administrator Do It

An administrator who can sign in needs no operator to help another one or to end their access. In the console, the page
**Platform administrators** (`/platform/admins`) has two buttons in the row of each other one. One whom an operator keeps
out can only be revoked, and one who has been revoked has no button:

- **Reset** asks why, and how they made sure of the person. The other one's passkeys, recovery codes and sessions at the
  platform console are over at once, and a mail brings them the link to a new setup. It works for 12 hours. Whoever does
  this makes sure of the person first, as in step 1 [below](#send-a-setup-link).
- **Revoke** asks why. The other one is no administrator any more, their sessions at the platform console are over at
  once, a setup link that they still have is void, and a mail tells them.

Neither changes what the same person has as an employee of a tenant: password, authenticator app and sessions there
stay. What is typed follows the rules of step 2 below. Nobody resets or revokes themselves, so one administrator always
stays. When two do it to each other at the same time, the second one gets `403` `platform-identity.actor_not_active`:
they have been revoked, or, after a reset, have no passkey until they have used the link in their mail.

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
opened at the platform console are over.

One thing to tell them: a device or password manager that still holds the old passkey replaces it as soon as they
register there, before the setup is completed. So they should do the setup in one go.

## When They Did Not Ask for It

The mail tells an administrator to call you at once when they did not ask for a link. Then:

1. **Make the link void:**

   ```sql
   BEGIN;
   SELECT id, username, email, status FROM sys_identity WHERE lower(email) = lower('admin@example.com') FOR UPDATE;
   UPDATE sys_setup_token SET used_at = now(), updated_at = now() WHERE identity_id = <id> AND used_at IS NULL
     AND purpose IN ('INITIAL_SETUP', 'RECOVERY_CODE', 'OPERATOR_RESET', 'ADMINISTRATOR_RESET');
   COMMIT;
   ```

2. **[Look up](#look-it-up) who had it sent**, and whether there is a `SETUP_TOKEN_USED` after it that the administrator
   knows nothing of. If so, somebody else is an administrator now:
   [keep them out](#keep-an-administrator-out-and-let-them-back-in) at once, with their passkeys and codes deleted.
3. **Ask the operator whose name is there.** If it was not them either, somebody else has their key. Take the key away:
   the [deployment guide](../../website/docs/guides/deployment.md#who-may-change-something) says how.

A link with the reason `administrator-reset` comes from the administrator in `operator_identity_id`, who has taken the
passkeys and recovery codes of the other one at the same time. Ask them. If it was not them, somebody else is signed in
as them: [keep them out](#keep-an-administrator-out-and-let-them-back-in) at once, with their passkeys and codes
deleted. Then send the first one a setup link.

A link with the reason `recovery-code` was sent by somebody who has one of the administrator's recovery codes. Then the
administrator makes new codes at `/auth/platform/account`.

A link with the reason `initial-setup` is for a new administrator, whom the one in `operator_identity_id` has added; it
is empty for the first administrator of a host. Every administrator whose account is open gets a mail that says so, the
one who added them too, and is asked to call you if it was not agreed on. Ask the one who added them. If it was not them,
somebody else is signed in as them: [keep them out](#keep-an-administrator-out-and-let-them-back-in) at once, and
everybody who was added in their name.

## The Mailbox Is Lost Too

Register the new address in the database, then send the link. Make sure of the person twice as carefully: this and an
operator's key are all it takes to become an administrator, so let a second operator look on.

```sql
BEGIN;
SELECT id, username, email, status FROM sys_identity
  WHERE lower(email) IN (lower('old@example.com'), lower('new@example.com')) FOR UPDATE;
UPDATE sys_identity SET email = lower('new@example.com'), updated_at = now() WHERE id = <id>;
UPDATE sys_setup_token SET used_at = now(), updated_at = now() WHERE identity_id = <id> AND used_at IS NULL
  AND purpose IN ('INITIAL_SETUP', 'RECOVERY_CODE', 'OPERATOR_RESET', 'ADMINISTRATOR_RESET');
COMMIT;
```

The `SELECT` has to find one row. If it finds two, the new address belongs to another account already: `ROLLBACK`, and
ask the person for a different address. The last `UPDATE` is for a link that may still lie in the lost mailbox.

## Keep an Administrator Out, and Let Them Back In

Do this when somebody else may have their passkey or their mailbox, or when they have left. If another administrator can
sign in, [they do it](#let-another-administrator-do-it) sooner, and the platform audit has it.

```sql
BEGIN;
SELECT id, username, email, status FROM sys_identity WHERE lower(email) = lower('admin@example.com') FOR UPDATE;
UPDATE sys_identity SET status = 'DISABLED', token_version = token_version + 1, updated_at = now() WHERE id = <id>;
UPDATE sys_setup_token SET used_at = now(), updated_at = now() WHERE identity_id = <id> AND used_at IS NULL;
COMMIT;
```

- They are out at once, everywhere. Setup links that are still in a mailbox are void. The console lists them as **Account
  closed**: the others can revoke them, but not reset them.
- If somebody else may have a passkey or a recovery code of theirs, delete them all before the `COMMIT`:

  ```sql
  DELETE FROM sys_platform_passkey WHERE identity_id = <id>;
  DELETE FROM sys_platform_recovery_code WHERE identity_id = <id>;
  ```

- If somebody else was signed in as them, [look up](#look-it-up) whom they have reset or revoked meanwhile. Those who
  were reset need a [setup link](#send-a-setup-link), and those who were revoked get the platform back, as below. Look
  whom they have added, too, and who was added by those, and keep out each of them whom nobody else knows:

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

- To take only the platform away, leave `sys_identity` as it is and change their grant instead. Another administrator
  does the same when they [revoke](#let-another-administrator-do-it) them. Their sessions at the platform console are
  over at once. From then on they can be invited to a tenant under the same mail address, which an active administrator
  cannot. If the account lacks a password or an authenticator app, they first get a mail to set both up. An account from
  the time when administrators signed in with these has both, unless they were [cleared](#clear-the-old-passwords), and
  they are the employee login:

  ```sql
  BEGIN;
  SELECT id, username, email, status FROM sys_identity WHERE lower(email) = lower('admin@example.com') FOR UPDATE;
  UPDATE sys_platform_admin SET status = 'REVOKED', revoked_at = now(), revoke_reason = '<why>', updated_at = now()
    WHERE identity_id = <id>;
  UPDATE sys_setup_token SET used_at = now(), updated_at = now() WHERE identity_id = <id> AND used_at IS NULL
    AND purpose IN ('INITIAL_SETUP', 'RECOVERY_CODE', 'OPERATOR_RESET', 'ADMINISTRATOR_RESET');
  COMMIT;
  ```

- Before you disable the only administrator who can sign in, make sure that another one can.

To let them back in, undo the one that was done, and only that one. If their passkeys are deleted, send them a
[setup link](#send-a-setup-link) afterwards.

- After `DISABLED`. Put back the status that the `SELECT` showed then: it is `PENDING_SETUP` for somebody who never
  finished their first setup.

  ```sql
  BEGIN;
  SELECT id, username, email, status FROM sys_identity WHERE lower(email) = lower('admin@example.com') FOR UPDATE;
  UPDATE sys_identity SET status = 'ACTIVE', updated_at = now() WHERE id = <id> AND status = 'DISABLED';
  COMMIT;
  ```

- After `REVOKED`, as long as they belong to no tenant: an administrator belongs to none. Keep the order. The first
  `UPDATE` ends the invitations that still wait for them; somebody else can be invited instead. The passkeys and
  recovery codes from before have to go: a revocation leaves them, they would work again, and somebody else may have
  one. If the last statement says `UPDATE 0`, nothing was given back: `ROLLBACK`, and look why. Either `<id>` is not
  theirs, or their grant is not `REVOKED`, or they have joined a tenant since then. In that last case they need a second
  account with another mail address for the platform, which
  [another administrator](../../website/docs/guides/deployment.md#another-administrator) adds. After the `COMMIT`, the
  query below must not find them. Then [clear the password](#clear-the-old-passwords) that they may still have.

  ```sql
  BEGIN;
  UPDATE sys_tenant_invitation SET status = 'REVOKED', revoked_at = now(), updated_at = now()
    WHERE lower(invitee_email) = lower('admin@example.com') AND status = 'PENDING';
  SELECT id, username, email, status FROM sys_identity WHERE lower(email) = lower('admin@example.com') FOR UPDATE;
  DELETE FROM sys_platform_passkey WHERE identity_id = <id>;
  DELETE FROM sys_platform_recovery_code WHERE identity_id = <id>;
  UPDATE sys_platform_admin SET status = 'ACTIVE', mfa_enabled = FALSE, revoked_at = NULL, revoked_by = NULL,
    revoke_reason = NULL, updated_at = now() WHERE identity_id = <id> AND status = 'REVOKED'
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

## Clear the Old Passwords

Administrators once signed in with a password and an authenticator app. They use passkeys now, and nothing asks for the
others any more, but an update leaves them where they are. This clears them for every administrator. Whoever belongs to a
tenant as well keeps theirs, because they sign in there with them:

```sql
BEGIN;
SELECT i.id FROM sys_identity i JOIN sys_platform_admin a ON a.identity_id = i.id WHERE a.status = 'ACTIVE'
  ORDER BY i.id FOR UPDATE OF i;
UPDATE sys_identity i SET password_hash = NULL, mfa_secret_encrypted = NULL, mfa_enabled = FALSE, mfa_bound_at = NULL,
  mfa_last_used_step = NULL, updated_at = now()
  WHERE (i.password_hash IS NOT NULL OR i.mfa_secret_encrypted IS NOT NULL OR i.mfa_enabled)
    AND EXISTS (SELECT 1 FROM sys_platform_admin a WHERE a.identity_id = i.id AND a.status = 'ACTIVE')
    AND NOT EXISTS (SELECT 1 FROM sys_tenant_member m WHERE m.identity_id = i.id AND m.status <> 'REVOKED')
    AND NOT EXISTS (SELECT 1 FROM sys_tenant_principal p WHERE p.identity_id = i.id AND p.status <> 'REVOKED')
  RETURNING i.id, i.username, i.email, i.status;
```

The last table names everybody whose are cleared. If they are the right ones, `COMMIT`, otherwise `ROLLBACK`, and do not
wait long: until then no administrator can sign in. After the `COMMIT` there is no way back but a backup. This is not in
the platform audit either, so write it down as above.

Do it once every host is on a version without that login. Do it again after an administrator has left their last tenant,
and after you have let somebody back in whose grant was `REVOKED`: they may still have theirs from before.

## Look It Up

```sql
SELECT created_at, action, operator_identity_id, resource_id, reason_code, error_code, context
  FROM sys_platform_audit_log
  WHERE action IN ('SETUP_TOKEN_ISSUED', 'SETUP_TOKEN_USED', 'SUPER_ADMIN_PASSWORD_RESET', 'SUPER_ADMIN_REVOKED')
    AND reason_code IS DISTINCT FROM 'tenant-first-owner-setup' -- the setup of an employee login
  ORDER BY created_at DESC LIMIT 20;
```

A link that an operator had sent has the reason `operator-reset`, and `context` names the operator, their reason and how
they made sure of the person. With an `error_code` it is a request that was refused, and no link was sent. The link of a
new administrator has the reason `initial-setup`, and `operator_identity_id` is the administrator who added them. The
administrator also gets a mail when a setup is completed.

`SUPER_ADMIN_PASSWORD_RESET` and `SUPER_ADMIN_REVOKED` are what one administrator did to another. The one in
`operator_identity_id` did it, `resource_id` is the `id` of the other one's row in `sys_platform_admin`, and `context`
has the reason, and for a reset how they made sure of the person. A `SUPER_ADMIN_REVOKED` without an
`operator_identity_id` is a first administrator who was replaced before the bootstrap was over; its `resource_id` is
their account.

With an `error_code` it was refused, and nothing has changed. Three kinds do not say that much: those that begin with
`persistence.`, `endpoint.idempotency_in_progress` and `platform.operation_failed`. It may have been done all the same,
and then the audit has it once more, without an `error_code`, at about the same time.

All of these are rare enough for an alarm each time. In Prometheus the mails are counted as
`brix_notification_sends_seconds_count`, with the `template` `platform.admin.setup.operator`,
`platform.admin.setup.initial`, `platform.admin.setup.administrator` or `platform.admin.notice.revoked`.

The mails that tell the administrators of a new one have `platform.admin.notice.administrator-added`. The new one has
been added by then, whatever becomes of these mails. They go out one after the other until the mail server refuses one,
or until 15 seconds are over, and then again from the start, with somebody else first. So while a mailbox is refused the
others may get theirs more than once, and with more than six administrators somebody may get none.

After the last try, some three minutes later, the message `IdentityAuditFactRecorded` is parked, and the log names each
mailbox that was refused, masked, at `event=notification.delivery_failed`. Have every one of them repaired, give the
account [another one](#the-mailbox-is-lost-too), or have the administrator revoked if they have left. Then
[replay the message](../../website/docs/guides/events-and-commands.md#operating) at the subscription
`platform-identity.identity-security-notice.v1`, and everybody gets the mail. If the replay is refused, the log names the
mailbox that is still in the way.
