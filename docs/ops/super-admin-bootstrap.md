# The First Platform Administrator

For the operators of a new installation. It comes without a platform administrator and without a password. Whoever has
the installation's setup code creates the first administrator, and a mail leads that person to register a passkey. Then
this way is closed, for good. The rules are in the super-admin blueprint (`BRX-SA-BOOT-001` to `BRX-SA-BOOT-006`).
Administrators who cannot sign in later have [a runbook of their own](platform-administrators.md).

## What the Host Needs

| Setting | Value |
|---------|-------|
| `brix.identity-provider.enabled` | `true`. The sessions of these pages and the page that the mail leads to are part of it. |
| `brix.identity-provider.issuer` | The address of the host under its final name, because a passkey belongs to that name: see the [deployment guide](../../website/docs/guides/deployment.md#passkeys-belong-to-a-domain). |
| `brix.identity.platform-admin-setup.setup-base-url` | The issuer and `/auth/platform/setup`. With none, or with one of another form, the host logs a warning at its start and creates no administrator. It does not notice a wrong name, and the mail would lead to that host. |
| `brix.platform.bootstrap.super-admin.enabled` | `true` |
| `brix.platform.bootstrap.super-admin.setup-code` | A long random secret, made for this installation: `openssl rand -base64 24`. An enabled host does not start with one that is easy to guess: shorter than 32 characters, of fewer than 8 different ones, the same piece over and over, with a word of a placeholder such as `change` or `password` in it, or without two of these three: digits, small letters, capital letters. |
| `brix.platform.bootstrap.super-admin.setup-code-ttl-seconds` | How long after its start the host takes the setup code: 15 minutes (`900`) unless you set it. |

It also needs a mail server.

Whoever holds the setup code decides who the first administrator is. So keep it with the host's other secrets, and hand
it over in person or by telephone, not by mail.

## Create the Administrator

1. Start the host, and open `/platform/bootstrap` at the address that `brix.identity-provider.issuer` names.
2. Within 15 minutes after the start, enter the setup code, and the name and the mail address of the person. The address
   must be new to the installation, and nobody but this person may read that mailbox.
3. The page says that the mail is out. It never shows the link, and neither does the log or the audit.
4. The person opens the link within 24 hours, registers a passkey, better two, and stores ten recovery codes. The last
   button completes the setup: now the account is active and the bootstrap is closed. They sign in at `/platform`.
5. Set `brix.platform.bootstrap.super-admin.enabled` to `false`, and take the setup code out of the configuration. A
   host that does not start without one gets another random value. The old one opens nothing any more, but as long as
   the bootstrap is enabled, the host still tells whoever tries a code in the 15 minutes after a start whether it is
   the right one.
6. Have them [add another administrator](../../website/docs/guides/deployment.md#another-administrator), so that the
   platform does not depend on one person.

If the browser is closed or the host stops on the way, nothing is lost. Before the last button the person opens the link
again and starts from the beginning; it works until its 24 hours are over. After it they sign in at `/platform` with the
new passkey.

## When It Does Not Work

If `/platform/bootstrap` leads to the login, the bootstrap is closed, or it is not enabled, or the host has no setup
code. Otherwise the page says what to do. The reason stands in the answer itself, as `error` or `errorCode`. The host
logs a wrong setup code and a page at another address as `event=identity.bff.bootstrap_refused`, with the reason and the
address of the caller.

| Answer | What to do |
|--------|------------|
| `400` `platform-identity.bootstrap_setup_code_invalid` | The setup code is not the one in the host's configuration. |
| `409` `platform-identity.bootstrap_setup_code_expired` | The host started more than 15 minutes ago and takes no setup code any more, whether it is the right one or not. Start it again, and submit the form at once. |
| `429` `too_many_attempts` | From this address came 20 wrong setup codes. Wait 15 minutes. If they were not yours, somebody is guessing: the log has their address. If that is your own proxy's, everybody counts as one caller: [name the proxy](../../website/docs/guides/deployment.md#behind-a-proxy). |
| `429` `too_many_requests` | Too many requests came from this address. Wait a minute. |
| `403` `origin_not_allowed` | The page was not opened at the address that `brix.identity-provider.issuer` names. Open it there; the log has it as `expected`. |
| `404` | The host has just started: submit the form again in a minute. If it has not, `brix.identity-provider.enabled` is not `true`. |
| `400` `platform-identity.bootstrap_session_invalid` | The five minutes of the page's session are over, or somebody else has entered the setup code meanwhile, or the host has started again with another one. Submit the form again. |
| `401`, or `403` `BFF_CSRF_REJECTED` | The page's session is over, or another tab of this browser has opened one. Submit the form again. If it stays at `401`, the browser does not keep the session's cookie: it needs `https`, or `http://localhost`, where an older Safari does not keep it either. |
| `409` `platform-identity.bootstrap_email_registered` | There is an account with this address. If it is the administrator you have created last, [have a new link sent](platform-administrators.md#send-a-setup-link) to them. If it is one who was replaced, see [below](#the-address-was-wrong). If it is neither, take another address. |
| `409` `platform-identity.bootstrap_disabled` | `brix.platform.bootstrap.super-admin.enabled` is not `true`. |
| `409` `platform-identity.bootstrap_closed` | An administrator has completed the setup. If it was none of yours, see [below](#somebody-else-was-faster). |
| `503` `platform-identity.setup_base_url_not_configured` | The address of the setup page is missing or wrong, see above. |
| `503` `platform-identity.notification_provider_missing` | The host has no module that sends mail, which is `platform-notification`. Waiting does not help. |
| `503` `temporarily_unavailable`, `persistence.unavailable` or `BFF_SESSION_UNAVAILABLE` | The host does not reach its Redis or its database; the log says which. Afterwards submit the form again. |
| `503` `notification.delivery.failed` or `notification.delivery.unavailable` | The mail server took no mail, and nobody was created. The log says why. Put it right, then submit the form again. A mail may have arrived all the same: only the link in the last one works. |
| `409` `endpoint.idempotency_in_progress` or `persistence.lock_timeout`, `500`, `502`, `504`, or no answer | Submit the form again: nobody is created twice. If that does not help, the log says why. |

### The Mail Did Not Come, or the Link Has Expired

[Have a new link sent](platform-administrators.md#send-a-setup-link) with your operator's key. It takes the place of the
one before.

### The Address Was Wrong

Create the administrator once more at `/platform/bootstrap`, with the right address, and do it at once: whoever reads
the wrong mailbox can become the administrator until then. If the host started more than 15 minutes ago, start it again
first. As soon as the new one is created, the one before loses the grant, and every link that was sent to them is void.
Only the administrator who was created last can complete the setup.

One who was replaced like that gets no link from an operator either: the log then says `reason=grant-not-active`. Their
address stays taken. If they were the right one after all, create them again with another address of theirs. If they
have no other, first [keep out](platform-administrators.md#keep-an-administrator-out-and-let-them-back-in) the one who
took their place, whose link works until then. Then let the right one back in as after `REVOKED`, and have a setup link
sent.

### Somebody Else Has the Setup Code

Give the host another setup code and start it again: the old one opens nothing any more, and a page that was open with
it creates nobody. Setting `brix.platform.bootstrap.super-admin.enabled` to `false` does the same. Neither stops a link
that is out already. So [look up](#look-it-up) whether there is a `BOOTSTRAP_ADMIN_CREATED` that is none of yours. If
there is, create your own administrator at once: that takes the grant from the one before and makes their link void.

### Somebody Else Was Faster

If the bootstrap is closed and it was none of your people, a stranger is the administrator now. It stays closed, so
leave `sys_bootstrap_state` as it is.

1. [Look up](#look-it-up) which account it is, and
   [keep it out](platform-administrators.md#keep-an-administrator-out-and-let-them-back-in) at once, with its passkeys
   and recovery codes deleted.
2. Give the account to the right person: register their address for it, as for
   [a lost mailbox](platform-administrators.md#the-mailbox-is-lost-too), let it back in, and have a setup link sent. If
   you had created them before the stranger came, that address is taken: use another one of theirs.
3. Find out who had the setup code, and look through the platform audit for what the stranger has done.

## Look It Up

```sql
SELECT completed_at, completed_by_identity_id FROM sys_bootstrap_state;

SELECT i.id, i.email, i.status, a.status AS grant_status, a.created_at, a.revoke_reason,
    (SELECT count(*) FROM sys_platform_passkey p WHERE p.identity_id = i.id) AS passkeys
  FROM sys_platform_admin a JOIN sys_identity i ON i.id = a.identity_id
  WHERE a.role = 'PLATFORM_SUPER_ADMIN' ORDER BY a.created_at;

SELECT created_at, action, resource_type, resource_id, operator_identity_id, reason_code, error_code
  FROM sys_platform_audit_log
  WHERE action IN ('BOOTSTRAP_SESSION_OPENED', 'SUPER_ADMIN_REVOKED', 'BOOTSTRAP_ADMIN_CREATED', 'SETUP_TOKEN_ISSUED',
    'IDENTITY_ACTIVATED', 'BOOTSTRAP_CLOSED') AND reason_code IS DISTINCT FROM 'tenant-first-owner-setup'
  ORDER BY created_at DESC LIMIT 20;
```

As long as `completed_at` is empty, the bootstrap is open. In the audit, `BOOTSTRAP_SESSION_OPENED` means that somebody
has entered the setup code. Then `resource_id` is the account: `SUPER_ADMIN_REVOKED` is one who had not finished and was
replaced, `BOOTSTRAP_ADMIN_CREATED` the new one, `SETUP_TOKEN_ISSUED` a link that was sent, and `IDENTITY_ACTIVATED` the
completed setup. `BOOTSTRAP_CLOSED` is the end of the bootstrap, by the account in `operator_identity_id`. A row with an
`error_code` was refused.

A `SUPER_ADMIN_REVOKED` whose `resource_type` is `PLATFORM_ADMIN` is from later: the administrator in
`operator_identity_id` has done it, and `resource_id` is the `id` in `sys_platform_admin`, not the account.
