---
id: changelog
title: Changelog
sidebar_label: Changelog
sidebar_position: 2
---

# Changelog

All notable changes to Brix Framework are documented here.

## [Unreleased] - the standard event chain

### ✨ Added

- **Contract tests for `UIAdapter`** (frontend BRX-FE-UI-001, §3.1). Every implementation of BrixUI passes the same tests:
  each component of the contract with its test id, class name, style and a screen reader's checks, and what a page relies
  on, such as the focus in a dialog, the label of an input or the value of a selection. They are in
  `@brix-sdk/ui-adapter-contract-tests` and run in CI for both adapters; what an adapter does not keep yet is a list in
  its test that only gets shorter.
- **The staff console lists the members of a tenant** (multi-tenant §9.8.2, §11.3). `GET /api/tenant/members` needs
  `tenant:member:read` and answers a page of members, the first who joined on top: id, address, role, status, when they
  joined, and whether it is the caller. `page` and `size` are those of every list of the platform: `page` starts at 1,
  `size` is 20 when left out and 100 at most, and the answer has `items`, `page`, `size` and `total`.
  - An owner or an administrator gets everybody in the tenant, whatever their status, and a plain member only themselves;
    `scope` in the answer says which. The address is left out when there is no account behind a member any more.
  - The staff console has a menu now, with its home page and the new page `/tenant/members`.
    `createPlatformTenantMenuSnapshot()` of `@brix-sdk/platform-tenant-web` gives it to the host, which shows each console
    the entries below its own address only.
  - `FirstOwnerInviteeIdentitySetupCapability` has `findIdentityEmails(ids)`, the addresses of several accounts at once. An
    implementation without it is asked for one after the other.
  - The manifest of platform-tenant requires `TenantMemberService`, which the plugin's own auto-configuration makes. A host
    that registers capabilities by hand registers this one, too, or the plugin does not start.
- **The staff of a tenant can invite colleagues, send an invitation again and take it back** (multi-tenant §5.5, §5.7
  and §9.8.2). The page `/tenant/members` of the staff console does it for whoever holds the permissions.
  - `GET /api/tenant/member-invitations` needs `tenant:member:read` and answers the invitations that nobody has accepted
    yet, the newest on top, in pages like the members. Each is `PENDING`, or `EXPIRED` once its link has run out.
    Whoever may read only their own record gets an empty page.
  - Three calls need `tenant:member:invite` and an `Idempotency-Key`. `POST /api/tenant/member-invitations` takes an
    `email` and a `role`, which is `OWNER`, `ADMIN` or `MEMBER`; `POST .../{invitationId}/resend` sends one again, and
    `DELETE .../{invitationId}` takes it back. An invitation that gives the role of an owner needs
    `tenant:owner:transfer` as well: without it each of them answers 403 `platform-tenant.owner_only`. So does inviting
    an address in another role while such an invitation of it has run out, since the new one would end it.
  - A link works for 7 days and is in the mail alone: the database keeps the hash of its token. Sending again makes the
    earlier link worthless.
  - 409 `platform-tenant.member_invitation_exists`: the address has an invitation in force. 409
    `platform-tenant.already_member`: it belongs to somebody in this tenant, whatever their status. Every other address
    is answered alike, whether it has an account or not. 409 `platform-tenant.member_invitation_not_pending` and 404
    `platform-tenant.member_invitation_not_found` are for the other two calls. 503 `notification.delivery.failed`: the
    mail has not gone out, and nothing has changed.
  - The tenant's audit has `MEMBER_INVITED`, `MEMBER_INVITATION_RESENT` and `MEMBER_INVITATION_REVOKED`, with the member
    who did it and the role, without the address.
  - The mail is the template `tenant.member.invitation` (`NotificationTemplateKeys.TENANT_MEMBER_INVITATION`), in
    Chinese and English, with `inviteUrl`, `tenantName` and `days`. It is in the language that the host is set to. The
    link opens the page of `brix.tenant.first-owner-invitation.invite-base-url`.
  - `FirstOwnerInviteeIdentitySetupCapability` has `findIdentityId(email)`, whose account an address is. To do in a host
    with an implementation of its own: answer it. Without it nobody is found, and somebody who is in the tenant already
    can be invited once more.
  - platform-tenant's migration V008 adds a check and a unique index to `sys_tenant_invitation`: what an invitation is
    for says who sends it and which role it may give, and an address has one open invitation of a tenant's own staff. No
    version has written a row that is in the way. If somebody has by hand, the migration names the first 20 such rows,
    and the host does not start until they are corrected. It takes the exclusive lock of the table, for which it waits
    10 seconds at most: whatever reads or writes an invitation waits until it commits, and nothing else does.
  - The previous version runs on the new table. It accepts no such invitation and leaves the row as it is.
  - The manifest of platform-tenant requires `MemberInvitationService`, too; a host that registers capabilities by hand
    registers it like `TenantMemberService`.
- **Somebody without an account can be invited, too** (multi-tenant 6.1.0 §5.7, §6.4; identity-auth BRX-IA-ONBOARD-002).
  Whoever cannot sign in yet, because they have no account or only half of one, gets a mail with a link to set up their
  password and authenticator instead of the invitation. Once that is done, a second mail brings the link of every open
  invitation that they have, from each tenant, with a new time limit.
  - The setup link works for 7 days, as long as the invitation, and once. An account has one that works: inviting the same
    person again, also from another tenant, replaces it. The one for a first owner still works for 24 hours.
  - Whoever invites them gets the same answer as for everybody else, also when the address belongs to a closed account or
    to a platform administrator. These get the invitation, and cannot accept it: the one cannot sign in, and the other
    learns from the page of the link that it takes another address.
  - An invitation that nobody can accept is not sent after a setup: one that has run out, and one to a tenant that is
    out of use. A first owner's that has run out is left out as well; before, it was sent with a new time limit. So is one
    to a tenant that does not wait for its first owner any more, for which the delivery failed before and was parked.
  - The new time limit shows in `GET /api/tenant/member-invitations`, from which whoever has invited somebody learns that
    they have set up their account.
  - An `email` of `POST /api/tenant/member-invitations` has 128 characters at most, as the name of an account.
  - While hosts of the version before run beside the new one, a setup that one of them hears of sends the invitations of
    first owners alone. To do then: send the others again.
  - The mail is the template `tenant.member.setup` (`NotificationTemplateKeys.TENANT_MEMBER_SETUP`), in Chinese and
    English, with `setupUrl`, `tenantName` and `days`.
  - `FirstOwnerInviteeIdentitySetupCapability` has `sendMemberSetupIfRequired(tenantId, tenantName, inviteeEmail)`. To do
    in a host with an implementation of its own: answer it. Without it the invitation goes out at once, also to somebody
    who cannot sign in.
  - The manifest of platform-tenant requires `InviteeService`, a third service of its own, like `TenantMemberService`. The
    internal contract `TenantAdministration` is 5.0.0 without `sendPendingFirstOwnerInvitationsAfterSetup`, which only
    platform-tenant itself called.
- **Whoever is invited by a tenant's staff accepts on the hosted page and is in** (multi-tenant 6.1.0 §5.7, §6.4,
  BRX-TENANT-ENTRY-005; identity-auth BRX-IA-ONBOARD-002). The link opens the page that first owners know. After password
  and authenticator it accepts the invitation and leads to the staff console of the tenant, also in a browser that is
  signed in to the console of another one.
  - `POST /api/tenant/first-owner-invitations/accept` accepts both kinds. The record of the invitation says which one it
    is, and the request cannot. The endpoint, its schemas, its action `first_owner_accept` and the codes that it had keep
    their names. An invitation of a later member makes an active member with the invitation's role and a profile, and
    `MEMBER_INVITATION_ACCEPTED` in the tenant's audit. The tenant keeps its status and the installation its slots, and
    `TenantFirstOwnerAccepted` is not published.
  - 409 `platform-tenant.already_member`: the account is in the tenant, whatever its status there. 409
    `platform-tenant.tenant_not_in_use`: the tenant takes nobody in now.
  - `TenantAccessCapability` has `findPendingInvitation(token)`, which finds both kinds and says which it is. To do in a
    host with an implementation of its own: answer it. Without it the links of first owners still work, through the older
    method.
  - The page tells a platform administrator at once that the invitation takes another address, before any password.
  - Only a refusal of platform-tenant makes the page call an invitation invalid. Any other failure, such as a lock that
    was not free in time, asks for another try; before, it said that the link was used, had run out or was taken back.
    Once the time for the login is over, the page asks for the link in the mail; before, it went on with a login without
    the invitation. Whoever may have accepted it already is led to the sign-in.
  - Only links that open nothing count towards the 20 that one address may try within `login.throttle-window`, here and
    on the page of the setup, so everybody in an office opens theirs.
  - An invitation that runs out while its acceptance waits for somebody else's change is refused; before, it was accepted.
  - A host of the version before calls these links invalid. To do while both run: open the link again later.
  - The internal contract `TenantAdministration` is 6.0.0 without `acceptFirstOwnerInvitation`, which only platform-tenant
    itself called, and platform-admin requires `>=6.0.0 <7.0.0`.
- **A plugin's endpoint can ask its staff for a recent proof of who they are** (root BRX-RS-SECURITY-015, multi-tenant
  §9.8.2, identity-auth BRX-IA-MFA-004 and §12). The manifest takes `authentication.stepUp` for a `tenant-actor`
  endpoint, with `acr: brix:aal2` and `maxAgePolicyRef: staff-step-up`. Whoever completed password and code more than 15
  minutes ago gets 401 `auth.step_up_required` with the challenge of RFC 9470, before the body, the
  `Idempotency-Key` and the handler. See
  [A recent proof of who it is](../guides/endpoints.md#a-recent-proof-of-who-it-is).
  - `platform-token` keeps `brix:aal2-phr` with `platform-step-up`, in a plugin's manifest, too. Any other pair, and a
    `stepUp` for any other caller, stops the host at its start.
  - A passkey is as good as a password and a code. A renewed session or a change to another tenant is no new proof.
  - `brix.runtime-shell.endpoints.staff-step-up` sets another time than 15 minutes, 1 minute at least.
  - The record `EndpointPolicies.Limits` has one more component, `staffStepUp`. `Limits.defaults` is as before.
  - To do in a host with an authentication adapter of its own: give staff `getAcr()` and `getAuthTime()`, too. Such an
    endpoint refuses everybody otherwise.
  - `AuthenticationContext.TWO_FACTORS` is the level `brix:aal2`.
  - An earlier host refuses a manifest with `stepUp`: bring the hosts to this version first, then such a plugin.
- **The staff of a tenant confirm who they are before they invite somebody, send an invitation again or take it back**
  (root BRX-RS-SECURITY-015, multi-tenant §9.8.2, identity-auth BRX-IA-MFA-004). Whoever completed password and code more
  than 15 minutes ago gives both once more in a small window at `/auth/verify`. The console then sends the same call again,
  with the same key; the page and what was typed there stay.
  - **A script or test that calls `POST /api/tenant/member-invitations`, `POST .../{invitationId}/resend` or
    `DELETE .../{invitationId}` with a console session signs in again first** when its login is older. It gets 401
    `auth.step_up_required` otherwise, and nothing has been done.
  - The window asks whoever is signed in, and takes nobody else. Wrong passwords and codes count together with those of the
    login. Somebody who has left the tenant meanwhile confirms nothing, and whoever goes to another tenant in another tab
    meanwhile starts again in the console.
  - The tenant's audit has `MEMBER_REVERIFIED` with the member for each confirmation. In the log of the host,
    `identity.login.succeeded` and `identity.login.failed` now end with `purpose=login`, `invitation` or `confirmation`.
  - `TenantAccessCapability` has `recordReverification(identityId, tenantId)`. To do in a host with an implementation of its
    own: answer it. Without it the window says after the code that the service is not available; the staff then sign out and
    in again, which is a recent proof as well.
  - Hosts of the version before do not know the page of the window. While they run beside the new one, whoever gets to one
    of them signs out and in again instead.
- **The staff of a tenant give a member another role** (multi-tenant §8.2 and §9.8.2, BRX-TENANT-AUTHZ-010).
  `PUT /api/tenant/members/{memberId}/role` takes `role`, which is `OWNER`, `ADMIN` or `MEMBER`, with an
  `Idempotency-Key`, and answers 204. It needs `tenant:member:update-role`, which owners and administrators hold, and a
  login of the last 15 minutes. The page `/tenant/members` of the staff console does it.
  - Only an owner, who holds `tenant:owner:transfer`, makes somebody an owner or changes one: 403
    `platform-tenant.owner_only` for everybody else. A tenant may have several. Whoever hands it over makes somebody
    else an owner first and steps down then.
  - 409 `platform-tenant.last_owner_protected`: the tenant would be left without an owner in use. 404
    `platform-tenant.member_not_found`: the tenant has no such member. Somebody who has the role already keeps it, and
    nothing is written.
  - The new role counts from the next call on. The membership's `authz_version` goes up, so that every token of the former
    role is refused with 401. `GET /bff/session` fetches new tokens as soon as it sees another version, and the console
    asks it after a 401 and sends the same call once more, with the same key: nobody signs in again. The buttons of a page
    follow when it is drawn again, the menu when the page is loaded again.
  - `GET /bff/session` answers 503 while the token endpoint cannot give the tokens of the new role; the console stays as
    it is then and says so. The answer has no `permissions` while they cannot be read, where it had an empty list, and a
    page that is open keeps those that it has. `tenantName` and `memberType` are those of now, no longer of the login.
  - While hosts of the former version still run beside new ones, a call to such a host is answered 404, and a session
    whose role has changed goes through the login page once.
  - To do in a client of its own that calls the BFF: ask `GET /bff/session` after a 401 before it sends anybody to the
    login.
  - The tenant's audit has `MEMBER_ROLE_CHANGED` with who did it, the member, and both roles.
- **The staff of a tenant take a member out of use, and put them back** (multi-tenant §8.1, BRX-TENANT-AUTHZ-010).
  `PUT /api/tenant/members/{memberId}/status` takes `status`, which is `DISABLED` or `ACTIVE`, with an `Idempotency-Key`,
  and answers 204. It needs `tenant:member:disable`, which owners and administrators hold, and a login of the last 15
  minutes. The page `/tenant/members` of the staff console does it, for everybody in the tenant but oneself.
  - 403 `platform-tenant.owner_only` for an owner, unless another owner does it; 409
    `platform-tenant.last_owner_protected` for the last owner in use; 404 `platform-tenant.member_not_found` for
    somebody whom the tenant does not have. Who is in that state already stays there, and nothing is written.
  - Whoever is out of use is refused with 401 from the next call on. `GET /bff/session` ends their session and answers
    `authenticated: false`, where it went on as before, so that the console leads them to the login page. There they get
    into another tenant of theirs, or read that there is none that they can enter. The same holds for the people of a
    tenant that is out of use. Before, they saw an error page each time until their login ran out.
  - Somebody who is back in use has the role that they had. A login of theirs that has not met a refusal meanwhile goes
    on.
  - 403 `platform-tenant.caller_changed`, here and for the role: the caller has been given another role, or taken out of
    use, while their call was on its way.
  - The tenant's audit has `MEMBER_DISABLED` and `MEMBER_ENABLED` with who did it and the member.
- **A platform administrator takes a tenant out of use, and puts it back** (multi-tenant §1.2 and §8.1, super-admin §6).
  `PATCH /api/platform/tenants/{tenantId}/status` takes `status`, which is `DISABLED` or `ACTIVE`, and a `reason` of one
  line, at most 200 characters, without a mail address or a link, with an `Idempotency-Key`, and answers 204. It needs
  `platform:tenant:update-status` and a passkey confirmation of the last 5 minutes. The tenants' page of the platform
  console had a button for it, which was answered 404 until now.
  - Nobody of that tenant gets in from the next call on, and those who are in are led to the login page, as with a member
    who is out of use. Nobody's role changes, and no data goes away.
  - A tenant out of use frees its place in the installation's quota. It needs one again to come back: 409
    `platform-tenant.installation_quota_exceeded` when there is none, and it stays out of use.
  - 409 `platform-tenant.tenant_status_not_changeable` for a tenant that waits for its first owner or is deleted, and
    for an archived one that is to go out of use, which nothing makes yet and which only comes back; 404
    `platform-tenant.tenant_not_found`. A tenant that is so already stays as it is, and the tenant's audit gets nothing.
  - The tenant's own audit has `TENANT_DISABLED` and `TENANT_ENABLED` with the reason and no member as the one who did it;
    the platform's audit has `TENANT_STATUS_CHANGED` with the administrator, the tenant, and `tenant-disabled` or
    `tenant-enabled` as its reason code, also when the tenant was so already. Do not put personal data into the reason:
    the owners and administrators of the tenant are to see it.
  - The internal contract `brix.internal.tenant.administration` is 6.1.0 with `changeTenantStatus`; `platform-admin`
    needs that version.
  - `platform-admin-web` no longer exports `PLATFORM_TENANT_TRANSITIONABLE_STATUS`: what can become of a tenant depends
    on its status.
- **Looks at tenants are in the platform's audit, too** (multi-tenant T-3). `GET /api/platform/tenants` records
  `TENANTS_VIEWED` with the tenants that its answer names, and
  `GET /api/platform/tenants/{tenantId}/first-owner-invitations/current` records `FIRST_OWNER_INVITATION_VIEWED` with
  the tenant and the invitation, each with the administrator who looked and the reason `platform-operation`. What they
  searched for and the addresses are not in it.
  - It is written before the answer is given away, also when the look failed: when it cannot be, the answer is
    `platform-admin.audit_write_failed` (503) and nothing else, as with the looks at messages.
  - The internal contract `brix.internal.platform.audit` is 1.3.0 with the two actions; `platform-admin` needs that
    version.
- **A read-only view of the host's messages for platform operational modules** (root BRX-RS-HOST-025, runtime-shell
  3.8.0). A module that lists `runtime.message-view` under `privileges.allowlist` of its `platform-operational.yaml`
  gets `context.runtimeView().messages()`, a `RuntimeMessageView`. Without the privilege the call fails with
  `runtime_view.privilege_denied`; a business plugin does not reach the interface at all.
  - `overview` tells how many messages wait in their outboxes, are not finished by the modules that take them and have
    stopped, lists what has stopped with its reason, and pages through the latest messages by type, status, id and time.
    `way` follows one message from its outbox to each module that takes it, or a command to its result. `content` gives
    the payload of one message.
  - The overview and the way hold neither a payload nor a partition key. The content leaves out every value that its
    schema does not class as `operational`, as one of the identifiers or as `personal-masked`, also a value without a
    class; a payload whose schema version the host does not have is left out whole.
  - It sends, replays and discards nothing, joins no consumer group and moves none. While Kafka does not answer, what
    only Kafka knows is `null`, and the rest is told. A module whose outbox cannot be read is named in `unread`; a database
    that is out of reach or too slow fails the call with `persistence.unavailable` or `persistence.timeout`. A search or a
    number that no message can have fails with `runtime_view.search_invalid`.
  - The module records each look in the platform audit before it gives anything of it away.
  - Code that makes a `HostRuntimeOperationalView` itself hands it a `RuntimeMessageView`, too. Authors of an
    `OutboxMessageStore` of their own implement `ownerId`, `latest` and `payload`, and give `OutboxBacklogSnapshot` the
    `oldestWaitingAge`; authors of an `EventInboxStore` implement `processedAt`. A transport that does not implement
    `EventSubscriptionTransport.unfinished` tells no numbers.
- **The platform console's endpoints for the messages of the host** (super-admin BRX-SA-OWNER-006, super-admin 5.2.0).
  `GET /api/platform/messages` answers what waits, what has stopped and the latest messages, by type, status, id and
  time. `GET /api/platform/messages/{messageId}` follows one message to the modules that take it.
  `GET /api/platform/messages/{messageId}/payload` gives the payload of one message as text in pieces, and says where the
  runtime left a value out.
  - The first two need `platform:message:read`, the last `platform:message:read-payload`. platform-auth's migration V8
    adds both and grants them to `PLATFORM_SUPER_ADMIN`; a token that a host of this version issues holds them.
  - Each look is one record of the platform audit, `MESSAGES_VIEWED` or `MESSAGE_PAYLOAD_VIEWED`, with the tenants that
    its answer names and the reason `platform-message-view`, also when the look failed. It is written first: when it
    cannot be, the answer is `platform-admin.audit_write_failed` (503) and nothing else. The internal contract
    `brix.internal.platform.audit` is 1.2.0 with the two actions.
  - `platform-admin.message_query_invalid` (400) and `platform-admin.message_not_found` (404) are new. A search that takes
    too long answers `persistence.timeout` (504).
- **Another platform administrator** (super-admin §15.4). `POST /api/platform/admins` takes `username`, `email` and
  `notes`, needs `platform:admin:create`, a recent proof of who it is and an `Idempotency-Key`, and answers the ids of
  the new administrator. A mail brings them the link to the setup of their passkey, as for the first one. See
  [Another administrator](../guides/deployment.md#another-administrator).
  - The new one always gets an account of their own: an address that has one already is refused with
    `platform-identity.email_registered` (409). It is the plain address, as a browser's e-mail field takes it, of at most
    254 characters. Whoever does not administer the platform any more gets `platform-identity.actor_not_active` (403),
    even while their token still says that they may.
  - Nobody is added when the mail server takes no mail, or when the record of the link cannot be kept. The audit has
    `SETUP_TOKEN_ISSUED` with the administrator who added them, and `SUPER_ADMIN_CREATED`. When only the second is
    missing, the answer is `platform-admin.audit_write_failed` (503): the same call with the same key writes it.
  - Every administrator whose account is open is told by mail, and so is whoever added the new one (template
    `platform.admin.notice.administrator-added`, with the two addresses and the time). It goes out after the new one has
    been added, and a mail server that is down then holds nobody up: it is tried again, and parked in the end. With more
    than one host, one of the version before may take the notice without sending the mails, which never go out then.
  - The internal contract `brix.internal.platform.identity-administration` is 2.1.0 with `createAdministrator`.
  - The console adds, resets and revokes on its page **Platform administrators**, whose forms the server refused. The
    page says who can sign in, who has not finished their setup, whom an operator keeps out and who has been revoked,
    warns while only one can sign in, and has Chinese texts in `PLATFORM_ADMIN_ZH_CN`.
  - An administrator in `GET /api/platform/admins` has `identityStatus`, whether their account is open, and
    `lastLoginAt`: `platform-admin/platform-admin` and `platform-admin/platform-admin-page` are 1.1.0, and the internal
    contract is 2.3.0. `mfaEnabled` says whether they have a passkey, without which nobody signs in.
- **One platform administrator resets or revokes another** (super-admin §8.2, BRX-SA-SEC-006; identity-auth
  BRX-IA-RECOVERY-001). `POST /api/platform/admins/{id}/reset-password` takes `reason` and `confirmation`, needs
  `platform:admin:reset-password` and sends the link to a new setup. `PATCH /api/platform/admins/{id}/revoke` takes
  `reason` and needs `platform:admin:revoke`. Both need a recent proof of who it is and an `Idempotency-Key`, and answer
  204. See [Administrators who have lost their passkeys](../guides/deployment.md#administrators-who-have-lost-their-passkeys)
  and [An administrator who leaves](../guides/deployment.md#an-administrator-who-leaves).
  - Refused are `platform-identity.administrator_not_found` (404), `platform-identity.administrator_not_active` (409),
    `platform-identity.own_account` (403) and `platform-identity.last_administrator` (409), and with
    `platform-identity.actor_not_active` (403) whoever does not administer the platform any more. Nobody is reset where
    no setup link can be sent: `platform-identity.notification_provider_missing`,
    `platform-identity.setup_base_url_not_configured`, `notification.delivery.failed` or
    `notification.delivery.unavailable` (503). `reason` and `confirmation` are one line of at most 200 characters,
    without mail addresses and links.
  - **A session at the platform console is over at once** when its administrator is reset or revoked, sets up again, or has
    their account closed; until now it went on for up to 15 minutes. The host asks for it on each request of the console,
    with the new `IdentityAccountCapability.platformLoginStands`. Its default says no: an identity module of your own that
    signs platform administrators in has to implement it, or nobody stays signed in.
  - Whoever removes every passkey on the account page that is older than their login signs in again at once, too. Keep the
    clocks of all hosts in step: after a setup on one that is ahead, each session of that administrator is over with its
    first request until the others have caught up.
  - The platform audit has `SUPER_ADMIN_PASSWORD_RESET` and `SUPER_ADMIN_REVOKED` with the administrator who did it and
    why, and for a reset how they made sure of the person. The event `IdentityAuditFactRecorded` is 1.2.0 with
    `administratorRequest`.
  - **With more than one host, use both when all of them have this version**: one of before records a revocation without
    the reason, and parks the event of a reset, which an operator replays when the last host has this version. It may also
    take the notice of a revocation without sending the mail, which never goes out then. And whoever completes another
    setup there leaves the link of a reset working for the rest of its 12 hours.
  - **When you go back to the version before**, links that such a reset has sent do not work there; an operator sends
    another one.
  - The internal contract `brix.internal.platform.identity-administration` is 2.2.0 with both. The mails have the new
    templates `platform.admin.setup.administrator` and `platform.admin.notice.revoked`.
- **A recent proof of who it is before the platform's dangerous operations** (root BRX-RS-SECURITY-015, super-admin
  BRX-SA-AUTH-007). A platform administrator who used their passkey more than 5 minutes ago uses it again before they add,
  reset or revoke an administrator, create a tenant, invite its first owner, send that invitation again or revoke it, or
  read what a message says. A renewed session is no new proof.
  - `platform-operational.yaml` takes `authentication.stepUp` for a `platform-token` endpoint. The runtime answers 401
    `auth.step_up_required` with the challenge of RFC 9470, before the body, the `Idempotency-Key` and the handler. See
    [A recent proof of who it is](../guides/endpoints.md#a-recent-proof-of-who-it-is).
  - `brix.runtime-shell.endpoints.platform-step-up` sets another time than 5 minutes, 1 minute at least.
  - **A script or test that calls these endpoints with a console session signs in again first** when its login is older.
  - `AuthenticatedPrincipal` has `getAcr()` and `getAuthTime()`, `null` where the authentication adapter does not say. An
    adapter of your own that gives platform administrators their identity implements both: these endpoints refuse everybody
    otherwise.
  - The console asks in a dialog and opens the hosted page `/auth/platform/verify` in a small window. After the passkey it
    sends the same call once more, with the same key; the page and what was typed there stay. A person who gives up gets
    the refusal, and nothing has been done.
  - Whoever is signed in and uses their passkey again confirms who they are, and does not sign in: the platform audit has
    `SUPER_ADMIN_REVERIFIED` for it, the last login stays, and no mail tells of a login. A host of the version before does
    not know that action: while one runs beside the new hosts, it may park the event. When all hosts have this version,
    look at `GET /actuator/events` and replay it.
  - A refused call is counted in `brix.endpoint.calls` as `step_up_required`, no longer as `denied`, and the log says
    `event=endpoint.step_up_required` with the endpoint and the caller.
  - Both consoles go on when another tab of the same person, staff in the same tenant, has opened a new session: a write
    that was refused for its CSRF token is sent once more with the new one. Until now the page said that the login had
    changed.
  - A login that takes the place of a session in the same browser ends that one when the new one is there. An answer that
    finds no session leaves the cookie, which opens nothing; it used to take the cookie back, and a late answer could take
    the new one.
  - Of two dialogs on top of each other only the upper one takes Escape. A dialog takes the
    focus when it opens, keeps it and gives it back, and has its own title for its name.
  - For web hosts: `createBffSessionAuthState` takes a `confirmUrl` and has `confirmation`, which asks, and `renew()`,
    which goes on with the session that another window of the same person has opened.
  - For web hosts with interceptors of their own: what `onResponseError` of one interceptor throws goes on to the next one and
    to the caller of `HttpCapability`. Until now the caller got the first error, whatever the interceptors had made of it.
- **No browser keeps what an endpoint answers**: the runtime sends `Cache-Control: no-store` with whatever an endpoint of
  a plugin or of an operational module answers, and with each error in the runtime's form (`errorCode`, `message`).
- **One event and command chain for every plugin.** Integration events and commands travel the same path: the
  publisher's outbox, the relay, Kafka, and the subscriber's inbox. Everything is declared in
  `META-INF/brix/plugin-manifest.yaml`. See [Events and Commands](../guides/events-and-commands.md).
- **Typed endpoints.** A handler implements `EndpointHandler<I, O>`, which has the root's shape now:
  `CompletionStage<O> handle(EndpointInvocation<I>)`.
  - The runtime builds `I` from the body or the query parameters and the path variables, checks it against
    `request.schemaRef`, and answers 400 `endpoint.invalid_request` with the broken paths and rules.
  - It answers with `response.status` (`200`, `201`, `202` or `204`) and checks `O` against `response.schemaRef`.
  - A handler fails with a `BrixException` whose code names an `ErrorCategory`, which the runtime maps to a status.
    `ErrorCode.category()` is new, and `INTERNAL` unless a code says otherwise.
  - `EndpointInvocation` carries a cancellation signal, set at the deadline; a late handler answers 504
    `endpoint.deadline_exceeded`.
  - Lists use `page`, `size` (at most 100) and `sort` and answer `Page` (`io.runtime.sdk.page`).
  - The samples' endpoints, and platform-tenant's FIRST_OWNER acceptance and tenant session, use the new shape.
    See [Endpoints](../guides/endpoints.md).
  - A platform operational module's endpoints use it too: `platform-operational.yaml` takes `response.status`, and its
    handlers are held to their schemas and status.
- **Calls to external services** (root BRX-RS-ERROR-014, A-11). A plugin declares each service under
  `externalServices` (`id`, `baseUrlRef` and its timeout, retry and concurrency policies) and calls it through
  `ExternalHttpCapability.service(id)` with a path within the service.
  - The host's directory `brix.external-services.<baseUrlRef>.base-url` gives the address, `https` only under a
    production profile.
  - An address that resolves to this host, a loopback, link-local or multicast address stops the plugin, and is
    refused again before every attempt.
  - Each call gets the earlier of its own deadline and the deadline of the call the plugin is handling, a limit of
    calls at once and a circuit breaker per plugin and service, bounded retries of idempotent methods, a size limit
    on the answer, and the trace. Redirects are not followed.
  - Failures are `external_http.*` codes; any answer is a response. Meter `brix.external_http.calls`. See
    [External services](../guides/external-services.md).
- **Endpoint deadlines, limits and traces.**
  - `timeout.policyRef` sets the deadline: `endpoint-default` (the host's endpoint deadline, 30 s), `interactive-read`
    (10 s) or `interactive-write` (15 s), set under `brix.runtime-shell.endpoints`. The plugin's transaction ends at
    the deadline.
  - Each endpoint runs at most 64 calls at once (`brix.runtime-shell.endpoints.concurrency`); one more answers 503
    `endpoint.rejected`.
  - Each call is a server span in a new trace, linked to a well-formed caller `traceparent`. Error bodies carry its
    `traceId`.
  - Meters `brix.endpoint.calls` and `brix.endpoint.in_flight`.
- **Tasks run.** A plugin declares its tasks under `tasks.provides` and binds a `ManagedTask`. The runtime's scheduler
  runs them:
  - triggers: `every:<duration>` aligned to the epoch, or `cron:<expression>` in UTC;
  - with `task-trigger`, one host per trigger, which claims it in the plugin's `<storageId>_task_run` table (created by
    the platform);
  - without overlapping runs, with a deadline, with optional retries, in the plugin's unit of work.

  Metrics `brix_task_*`. Platform operational modules' tasks use the same scheduler. Host settings `brix.tasks.*`; a
  trigger more frequent than `brix.tasks.min-interval` (default one minute) stops the plugin. See
  [Tasks](../guides/tasks.md).
- **Published contracts are pinned.** `contracts.api` holds the SHA-256 of every schema version a module ships,
  whatever uses it (a query, a command, an event, an endpoint's request or response, an entrusted record), so a
  published file cannot change: a change is a new version (a patch for documentation). platform-admin,
  platform-tenant and platform-audit-api run `ContractSourcesTest` for their own schemas, and the samples' api
  listings pin their endpoint schemas too. A new module locks its contracts from the start: the governed plugin
  scaffold puts `ContractSourcesTest` in its api module, and `RepositoryContractLocksTest` fails the build when a
  module ships a schema, query, command or event contract without a listing and that test.
  Events get contract files, `META-INF/brix/events/<eventType>/<version>.json`, which `EventSchemaContract` requires
  next to each published schema; their payloads are checked against the contract subset and against their earlier
  minor versions. platform-tenant's `TenantFirstOwnerAccepted` schema moves to `platform-tenant-api`, and
  platform-identity checks its two event schemas in its own build.
- **Typed commands.** The owner of a command publishes its contract in its api artifact
  (`META-INF/brix/commands/<commandType>/<version>.json`); the generator writes the request record and a
  `CommandType` constant. A sender declares the command under `commands.consumes` with its version range and whether
  it requires it, and names no policies: the command is delivered under its provider's, and a sender's timeout, retry
  or idempotency policy stops the plugin at startup. The sender submits the generated type through
  `CommandCapability.client(...)`: the runtime takes the tenant from the current call and records the sender and the
  version. The owner applies a command once per business key of the sender and tenant. An access policy can
  require a user holding a permission (`on-behalf-of:<permission>`). See
  [Commands](../guides/events-and-commands.md#commands).
- **Command status.** A sender reads where each command it sent stands with `CommandClient.status(commandId)`:
  `QUEUED`, `SUCCEEDED`, `DUPLICATE` (an earlier command with the same key took effect; the status names it),
  `PARKED`, `DISCARDED` or `UNKNOWN`. Only the sender reads it, in the tenant it sent the command in. The provider
  records each command that took no key in the new `<storageId>_command_outcome` table, and an operator's discard of a
  command the provider parked on Kafka is recorded there before the command is let go. See
  [Reading a command's status](../guides/events-and-commands.md#reading-a-commands-status).
- **A key reused with other content is a conflict.** The provider keeps a fingerprint of the payload with each key
  (`request_fingerprint`, a second migration of `<storageId>_command_idempotency`). A later command with the same key
  and another fingerprint does not run and is not retried or parked: its sender reads `CONFLICT` with
  `command.idempotency_conflict`, and `brix_command_idempotency_conflicts_total` counts it. The same content written
  another way is still a duplicate. Two commands with the same key at once no longer fail one delivery: the second
  waits for the first's transaction, then is a duplicate or a conflict. The sample's `sample-orders.cancel-order` 1.1.0
  adds the reason `DAMAGED`, and a refusal can name it.
- **A command handler can reject a command.** It throws a `BrixException` whose code's category is `INVALID`,
  `DENIED`, `NOT_FOUND` or `CONFLICT`. Its unit of work rolls back, and the provider records the rejection with the
  code in a short transaction of its own. The sender reads `REJECTED` with the code. The command is not retried or
  parked, and it takes no key, so a later command with the key runs. Any other failure is retried and then parked, as
  before. `sample-orders` rejects the cancellation of an order it does not have with `sample-orders.order_not_found`.
- **A category for a failure a concurrent change caused.** `ErrorCategory.ABORTED` names work abandoned because a
  concurrent change got in the way, such as another write to the same row first or a lock that was not free in time:
  the same request may succeed when tried again. An endpoint answers it 409, as `CONFLICT`, and its meters count it
  as a conflict. A command handler that fails with it is retried, never rejected: only `INVALID`, `DENIED`,
  `NOT_FOUND` and `CONFLICT` reject (root BRX-RS-MESSAGE-030). `persistence.optimistic_lock_conflict` and
  `persistence.lock_timeout` use it.
- **Repeating a call.** An endpoint that declares `idempotency.mode: required` replays its results (root
  BRX-RS-MANIFEST-018). The caller names a key in the `Idempotency-Key` header. The first call keeps its status and
  body with its writes, in the new `<storageId>_endpoint_idempotency`; a later call with the same content gets them
  again with `Idempotent-Replayed: true`, and the handler does not run. A call that fails keeps nothing. Without a key
  the call is answered 400 `endpoint.idempotency_key_required`, with other content 422
  `endpoint.idempotency_conflict`, and while the first has not finished 409 `endpoint.idempotency_in_progress`.
  `EndpointInvocation.idempotency()` gives the handler its key, and `brix.endpoint.calls` has the outcome `replayed`.
  `sample-orders`' `POST /api/sample-orders/orders` now requires a key. A platform operational endpoint replays too:
  it names the internal contract it writes through, the owner keeps the contract's result with its write, and a call
  that stopped after the owner committed goes on from there. See
  [Repeating a call](../guides/endpoints.md#repeating-a-call).
- **BEST_EFFORT from the same bus.** `publishIntegration` sends a BEST_EFFORT event directly after the unit of work
  commits.
- **Messaging tables from the platform.** The platform creates `<storageId>_outbox`, `<storageId>_inbox`,
  `<storageId>_command_idempotency`, `<storageId>_command_outcome` and `<storageId>_endpoint_idempotency` from its own
  versioned migrations. Plugins write no messaging DDL.
- **Operations.**
  - Parked messages can be replayed, one at a time or a whole subscription's, or discarded, and published ones can be
    republished within retention. Each action is recorded in the platform audit with an operator and a reason.
  - Outbox, inbox and idempotency records are cleaned up after 14 and 30 days.
  - New metrics and alerts.
- **Production Kafka.** Under the `prod`/`production` profile the host requires TLS with client certificates, three
  replicas, two in-sync replicas and at least 12 partitions per event and command topic. An event or command topic
  that already exists with fewer partitions is refused: nothing is sent to it or consumed from it until its
  partitions are raised, the outbox keeps its messages without spending attempts, and the host's health is DOWN
  meanwhile. Elsewhere such a topic is only reported.
- **Sample plugins** (`packages/@brix/samples`): a publisher and a subscriber run end to end on PostgreSQL and Kafka.
  See the [Event-Driven Plugin Example](../examples/event-driven-plugin.md).
- **Typed queries.** A plugin reads another plugin's data through a query that plugin publishes: the contract and its
  generated types live in the provider's api artifact, the caller declares the query under `queries.consumes` and
  calls `QueryCapability.client(...)`. The runtime resolves the provider, passes on the caller, user, tenant and
  deadline, applies the access policy, a circuit breaker and a concurrency limit, and runs the provider read-only.
  platform-tenant publishes `TenantReferenceQuery` in the new `platform-tenant-api` artifact. See
  [Queries](../guides/queries.md).

- **Platform code and plugins authorize on permissions, not role names.** `NoRoleNameAuthorizationRule` refuses a
  call to `hasRole` or `hasAnyRole`, and a method reference to them, whatever declares the method; declaring one is no
  call. The commons profile, the plugin profile and platform-admin's architecture test run it (super-admin
  BRX-SA-AUTH-006, multi-tenant T-29). In UI code the ESLint rule `@brix-architecture/no-role-authorization` refuses a
  call to `hasRole`, `hasAnyRole` or `hasAllRoles` (frontend BRX-FE-ROUTE-002), in every package whose ESLint config
  parses its TypeScript.
- **Plugins take query and command types from the generated constants** (root A-22). The SDK annotation
  `io.runtime.sdk.query.GeneratedContractConstants` (class retention) marks the constants classes the contract
  generator writes, such as `SampleShippingQueries` and `SampleOrdersCommands`.
  `GeneratedContractClientsRule.noHandMadeQueryOrCommandTypes`, in the plugin profile, refuses a class without that
  mark that calls or references `CommandType.of`, `QueryType.of` or `QueryType.optional`, whatever its package. Only
  the generated constants of either repository called them.
- **A plugin generated by `create-brix phase7 plugin` runs the Architecture Guard.** Its api, core and server modules
  each have an `ArchitectureTest` that applies `BrixArchitectureRules.pluginProfile()` to the module's own classes
  (`ModuleClasses`), with `io.brix:architecture-guard` at test scope in the runtime's version; the parent pom takes
  JUnit from the platform's BOM (6.0.3), so every module resolves the same JUnit. Until a module has classes, its rules
  are reported as skipped. A generated plugin used to run no guard rule at all. A platform operational module from
  `create-brix phase7 operational` has an `ArchitectureTest` that applies `operationalProfile()` to its classes the
  same way.
- **A plugin's api module runs the plugin profile too**, by its `moduleKind` (root BRX-RS-MANIFEST-009), as its core
  and server modules do. The samples' sample-orders-api, its `internal` contract package included, and
  sample-shipping-api now do, reading their own classes with `ModuleClasses`; the platform's api modules already did.
- **An architecture test can read its own module's classes.** `ModuleClasses`, for `@AnalyzeClasses(locations = ...)`,
  gives the module's `target/classes`, whatever the packages, where a plugin's artifacts share package names. A module
  that has no classes yet, such as a new plugin's api or core module, has its rules reported as skipped, with the
  reason, until it has classes; one with Java sources but no classes fails.
- **A module lists the `@Value` reads it already has, member by member.** `ConfigViaCapabilityRule.noSpringValue`
  lets through the members a module names as `<class>#<member>` in `META-INF/brix/guard/spring-value-readers.txt` of
  its test resources, and nothing else: a new `@Value` field, method or parameter fails, in a listed class too. A
  module without a list is checked as before. It is for the platform modules that are still assembled by Spring, under
  an exemption, until they read their configuration through `ConfigCapability`.
- **Plugins reach their data only through `PersistenceCapability`** (root A-13, BRX-RS-DATA-025). The plugin profile
  refuses, in every class of a module: JDBC (`java.sql`, `javax.sql`, Spring JDBC's templates and data source
  support); Spring ORM and Spring DAO, their exception types included, even when a class only catches one; the
  migration engines Flyway and Liquibase; jOOQ, MyBatis, MyBatis-Plus, Querydsl, EclipseLink and OpenJPA; and
  R2DBC. It also refuses native SQL in any form: `@Query(nativeQuery = true)`,
  `@NativeQuery`, `@Procedure`, named native queries, stored procedures and their result mappings, calls to
  `createNativeQuery` and the other methods that run native SQL, and JPQL that calls a database function through
  `FUNCTION(...)` or `sql(...)`; a mapping that names a schema or a catalog (DATA-037); and Spring's transaction
  API and JTA (DATA-028): `@Transactional`, `TransactionTemplate`, transaction managers and synchronizations,
  transactional event listeners; and the container's ways to repositories and entities (DATA-026, DATA-027):
  `@EnableJpaRepositories` and the rest of Spring Data's repository configuration, Spring Data's repository
  factories and their infrastructure, `@EntityScan` with its scanner and scanned packages, `@Repository` and
  `@ComponentScan`; and the persistence API outside DATA-024's whitelist: any Jakarta Persistence type it does not
  list (such as `@GeneratedValue`, `@Lob`, `@ElementCollection`, `EntityManager` and the exception types), all of
  `javax.persistence`, Hibernate beyond `@JdbcTypeCode(SqlTypes.JSON)`, Spring Data beyond the declarative repository
  types, `@JdbcTypeCode` with another type code, `@Modifying(clearAutomatically = true)` without
  `flushAutomatically = true`, and DDL written into a mapping (root 3.5.0 DATA-024 item 5): `columnDefinition`,
  `options`, `comment` or `foreignKeyDefinition` on a whitelisted Jakarta Persistence annotation, nested ones included
  (`@Index` in `@Table`, `@ForeignKey` in `@JoinColumn`), an empty value too; the migrations hold column types,
  comments, check constraints and foreign key definitions, and a long text is `length = Integer.MAX_VALUE`. An
  annotation counts with the values a class sets on it, not with its members' defaults (`@Query`'s default query
  rewriter belongs to `@Query`). A plugin maps its entities, declares Spring Data repository interfaces queried in
  JPQL, takes them from `PersistenceCapability` and works in its unit of work; keys come from `IdGeneratorCapability`;
  the runtime registers the owner's entities from the manifest, binds the owner's schema, runs the migrations and turns
  failures into `PersistenceCapabilityException` codes. No plugin module of either repository uses any of the others.
- **A plugin's api module has a profile of its own** (root BRX-RS-MANIFEST-006). `BrixArchitectureRules.pluginApiProfile()`
  runs every rule of the plugin profile and `ApiContractRule.onlyContractTypes`: an api class uses only the JDK's
  `java` packages, the L2A contract (`io.runtime.sdk`) and the classes of its own module, the ones its test imports.
  Spring and Spring Data, Jakarta APIs such as Bean Validation, Jackson, Swagger, Hibernate, Lombok's `@Generated` and
  any other library fail, annotation-only or class-retained, and so do another plugin's classes and the JDK's `javax`
  packages. An annotation counts with the values a class sets on it, not with its members' defaults. ArchUnit does not
  see an annotation written only on a type argument, such as `List<@NotBlank String>`. The profile's
  `ApiContractRule.noRuntimeSide` keeps an api class from implementing or reaching the runtime (root
  BRX-RS-MANIFEST-011, LAYER-005): no plugin SPI or `PluginContext`, no internal contract provider, and no capability,
  capability handle or `CapabilityRegistry` (`TenantTarget` stays allowed).
  The platform's api modules, the samples' and the api module of a plugin `create-brix phase7 plugin` generates run
  `pluginApiProfile()` instead of `pluginProfile()`; none of them uses anything the two rules refuse.
- **Every plugin and operational module of brix runs the guard profile of its kind, or the build fails.** The guard
  module's `RepositoryGuardProfilesTest` walks the repository and takes each module's `moduleKind` from metadata only
  (root BRX-RS-MANIFEST-009): the `modules[]` of a plugin's `plugin-manifest.yaml` and an operational module's
  `platform-operational.yaml`. Each such module has a test under `src/test/java` that reads its classes with
  `@AnalyzeClasses(locations = ModuleClasses.class)`, has no `@Disabled` or `@ArchIgnore`, and calls the profile of
  its kind: `pluginApiProfile()` for `plugin-api`, `pluginProfile()` for `plugin-core` and `plugin-server` and
  `operationalProfile()` for `platform-operational`. A test that calls the profile of another kind fails;
  `commonsProfile()` may come on top. A module with main classes under a plugin root is listed by a manifest as one of
  the three plugin kinds, a manifest entry names a module of the repository, and a module has one kind. The sixteen
  plugin and operational modules of brix pass. Architecture Check's guard job and Code Coverage run it. See
  [Every Module Runs Its Profile](../guides/testing.md#every-module-runs-its-profile).
- **An api module declares nothing but the L2A contract, and an api or core module registers nothing.** The same test
  fails when an api module's pom, or a parent pom of it, declares a dependency other than `io.brix:runtime-sdk-api`
  outside test scope, its profiles included (root BRX-RS-MANIFEST-006), and when an api or core module ships a
  ServiceLoader registration (`META-INF/services`) or Spring auto-configuration or factories
  (`META-INF/spring.factories`, `META-INF/spring/`) in its main resources (MANIFEST-011: the server module publishes
  the plugin's provider). The five api modules and three core modules of brix pass.
- **Plugins use no reflection** (root A-2, BRX-RS-ERROR-005, MANIFEST-016, MANIFEST-019). The plugin profile's new
  rule `noReflection` (`NoReflectionRule`) fails a class, whatever its package, that uses the JDK's reflection API
  (`java.lang.reflect`, `java.lang.invoke`, `java.beans`, `Package`); a member of `Class` beyond a type token's, which
  are its names, `isInstance`, `cast`, `isAssignableFrom`, the kind checks, arrays and enum constants, `getResource`
  and `getResourceAsStream` (a member a later JDK adds is refused until the guard lists it); a way to load code (class
  loaders, a thread's context class loader, `ServiceLoader`, modules and module layers, `java.lang.instrument`, `load`
  and `loadLibrary` of `System` and `Runtime`, `java.lang.foreign`); the JDK's internals (`sun.misc`, `sun.reflect`,
  `jdk.internal`); or the reflection, bytecode and class loading helpers of the libraries a plugin can reach, by their
  real names: Spring's (`ReflectionUtils`, `ClassUtils`, `BeanUtils`, bean wrappers, CGLIB, Objenesis, ASM, AOP and
  the rest), Byte Buddy, ASM, CGLIB, Objenesis, Javassist, Commons Lang and Commons BeanUtils, Guava's
  `com.google.common.reflect`, Reflections, ClassGraph, Jackson's introspection, `ClassUtil` and `TypeFactory` finding
  a class by its name, Kotlin reflection, AspectJ, the JAXB runtime, Swagger's and Resilience4j's helpers and
  MapStruct's `Mappers`. The list is closed: a helper it does not name passes. A serializable lambda passes (javac's
  `SerializedLambda` only describes it), and so do lambdas, records, string concatenation and pattern switches. A
  plugin takes its capabilities from `PluginContext.require()` or `find()`, calls other plugins through their
  generated clients, wires itself in explicit code and reads its own resources with `Class.getResourceAsStream`. The
  rule judges what a class names and is no sandbox: code called by a name held in data passes it, and code the
  platform does not trust runs in a process of its own (root AUTH-001, AUTH-002, S-11). The fourteen api, core and
  server modules of brix's plugins pass, `PasswordPolicy` since it reads its list through its own class (see
  Changed). See [Standard Architecture Rules](../guides/testing.md#standard-architecture-rules).
- **Plugins create no unmanaged threads** (root A-24, MANIFEST-014, MANIFEST-026, MANIFEST-029, MANIFEST-030). The
  plugin profile's new rule `noUnmanagedThreads` (`NoUnmanagedThreadsRule`) fails a class, whatever its package, that
  creates a thread or changes one (any member of `Thread` beyond reading, interrupting or waiting on a thread; a member
  a later JDK adds is refused until the guard lists it, and `Thread.Builder` with it); uses a pool or hands work over
  (`Executor` and every class assignable to it, `Executors`, `ThreadFactory`, `ForkJoinTask`, `ForkJoinWorkerThread`,
  `CompletionService`, `RejectedExecutionHandler`, `SubmissionPublisher`, `StructuredTaskScope`); runs work on the
  JDK's common pool or its timer thread (a `CompletionStage`'s `*Async` members, `delayedExecutor`, `defaultExecutor`,
  `orTimeout`, `completeOnTimeout`, parallel streams, the parallel members of `Arrays` and `ConcurrentHashMap`); uses
  the JDK's other types with threads of their own (`java.util.Timer`, `TimerTask`, Swing's and JMX's timers, `Cleaner`,
  `WatchService`, the asynchronous file channel and channel group); starts or reaches a process or adds a shutdown
  hook; or uses, by their real names, Spring's scheduling and tasks (`@Scheduled`, `@Async`, `@EnableScheduling`,
  `@EnableAsync`, `TaskScheduler`, `TaskExecutor`, Spring Boot's task builders, `FutureUtils`), a scheduler (Quartz,
  ShedLock, JobRunr, db-scheduler, XXL-JOB, ElasticJob, PowerJob) or a library with threads of its own (Reactor, RxJava,
  Kotlin's coroutines, Vert.x, Akka, Pekko, Guava's `util.concurrent`, Tomcat's thread pools, Hutool's threads and
  cron, the thread factories, pools and schedulers of Commons Lang, Resilience4j and Micrometer). The list of
  libraries is closed:
  one it does not name passes, unless a type of it is assignable to one of the JDK's types. Waiting passes, and so do
  locks, atomics, concurrent collections, `ThreadLocal` and composing a `CompletionStage` without `Async`. A plugin
  declares a task under `tasks.provides` in its manifest and implements `ManagedTask`, a handler returns a
  `CompletionStage`, and work for later goes out through the Outbox as an event or a command. The rule judges what a
  class names: a stream made parallel by an argument (`StreamSupport.stream(spliterator, true)`) passes it. The
  fourteen api, core and server modules of brix's plugins pass. See
  [Standard Architecture Rules](../guides/testing.md#standard-architecture-rules).
- **Platform role and permission IDs in `platform-auth-api`** (super-admin 4.0.1 §4). The new artifact holds
  `io.brix.platform.auth.api.RoleCode` (`PLATFORM_SUPER_ADMIN`) and `PermissionCode` (the catalog's ten `platform:*`
  IDs), with no implementation and no dependency. platform-admin names them from there: an operational module may
  depend on a contract, never on platform-auth itself. A test pins every ID: once published, an ID never changes and
  is never reused.
- **An internal contract publishes through its plugin's own outbox** (root BRX-RS-HOST-022, DATA-008, MESSAGE-022).
  A contract factory that asks `requireOwnerCapability(EventBusCapability.class)` gets the event bus the plugin's
  `PluginContext` gives its handlers, when the manifest declares `EventBusCapability`: CRITICAL and STANDARD events go
  to the plugin's `data.outbox` in the contract call's unit of work and commit or roll back with its writes;
  BEST_EFFORT events leave after the commit. The request used to fail with
  `internal_contract.owner_capability_undeclared`, so a contract could announce nothing it changed. A plugin that does
  not declare the bus is refused as before, a host without owner persistence answers
  `internal_contract.owner_event_bus_missing`, and the host's direct bus is never handed to a contract. An operational
  module's contracts get no bus. See
  [Publish from an internal contract](../guides/events-and-commands.md#5-publish-from-an-internal-contract).
- **The samples publish from an internal contract.** When an operator changes an order's quantity, sample-orders'
  `OrderCorrections` publishes STANDARD `SampleOrderQuantityAdjusted` (schema
  `sample-orders/sample-order-quantity-adjusted` 1.0.0, in the module's `contracts.api` listing) through the plugin's
  outbox, with the change. sample-shipping subscribes with `sample-shipping.follow-quantity.v1`. The event carries the
  order's state and version, so the shipment keeps whichever of it and `SampleOrderPlaced` is newer, and either event
  prepares the shipment: events of different types are not ordered. A `SampleOrderPlaced` that arrives after a change
  now leaves the shipment as it is, where it used to fail on the existing shipment.
- **Every push is scanned for secrets.** A new CI workflow, Secret Scan, runs gitleaks, a pinned release checked
  by its sha256, over every commit of the pushed history and over the files as they are now, on every push to any
  branch and every pull request. A finding names the rule, the file, the line and the commit, never the value, and
  fails the run; so does a committed private key, key store or `.env` file. A test sample that has to stay carries
  `gitleaks:allow` and its reason; findings in old commits are listed by fingerprint in `.gitleaksignore`.
- **The platform console is a client of the identity protocol surface** (identity-auth BRX-IA-CLIENT-001, super-admin
  BRX-SA-AUTH-003). `platform-console` stands next to `tenant-console`, with its own redirect URI, login page, secret
  and refresh tokens, and neither takes the other's login or code. It takes only the login of a platform administrator
  who used a passkey (`brix:aal2-phr`). Such a login is good for one authorization code within five minutes, so every
  login uses the passkey again. The access token names no tenant, lives 15 minutes at most, and is renewed only while
  the identity and the administrator's grant are active.
  - `JwtIssuerCapability.issuePlatformAccessToken(PlatformAccessTokenRequest, AuthenticationContext)` signs that token.
    A host with an issuer of its own implements it; the default refuses. An `AuthenticationContext` that is
    `brix:aal2-phr` names the key it was made with in `amr`, `hwk` or `swk`, or cannot be made (root S-19).
  - New settings under `brix.identity-provider.platform-console`: `client-secret`, which the host makes up at each start
    unless it is set, and `absolute-timeout` (12 hours), after which an administrator signs in again.
  - The log says why a login gets no code or no tokens, for staff as well: `identity.authorization.refused` and
    `identity.token.refused` name the client, the identity and the reason, such as `grant_ended`.
- **The platform console has a session of its own at the BFF** (identity-auth §8 and §12, super-admin BRX-SA-SEC-014).
  `GET /bff/platform/login`, `/bff/platform/callback` and `/bff/platform/session` and `POST /bff/platform/logout` do for
  administrators what `/bff/**` does for staff. The browser gets the cookie `__Host-brix-platform-session` and a CSRF
  token, never an access, refresh or ID token. The session ends after 30 minutes without use, and after 12 hours anyway.
  A logout ends it with its refresh token and its login, and leaves a staff login of the same browser alone.
  - A browser can be signed in to both consoles, so the path of a request says which session it is of: below
    `/api/platform/` the platform console's, everywhere else the tenant console's. A staff session does not reach
    `/api/platform/**` any more: such a request is answered 401, no longer 403.
  - New settings under `brix.identity-provider.platform-console`: `idle-timeout` (30 minutes) and `app-path`
    (`/platform`), where a login lands or below.
  - A host whose `idle-timeout` or `absolute-timeout`, there or under `brix.identity-provider.session`, is shorter than
    a minute does not start. A number without a unit means milliseconds, and every session would be over at once.
  - The log lines `identity.bff.*` name the `client`, except the two of a tenant's: `switch_denied` and
    `permissions_unavailable`.
- **Platform administrators' passkeys and recovery codes have a place** (identity-auth BRX-IA-CRED-002 and
  BRX-IA-CRED-004, super-admin §3.1 and §15.3, multi-tenant §6.1). platform-identity's migration V009 adds the tables
  `sys_platform_passkey` and `sys_platform_recovery_code`, and to `sys_platform_admin` the random user handle that an
  administrator's passkeys are registered under. It changes nothing else, so the version before it still runs. A
  passkey is stored with its public key, a recovery code only as a hash.
  - `IdentityAccountCapability.findPlatformPasskey(String)` gives the platform's login page what it checks a signature
    with, and `completePlatformPasskeyLogin(PlatformPasskeyUse)` decides the login: the identity and the grant have to be
    active, and a signature counter has to grow. Both have defaults, which find no passkey and sign nobody in.
  - Both tables are on the list of global tables, `TenantIsolationRegister`.
  - New audit actions `PASSKEY_REGISTERED`, `RECOVERY_CODES_GENERATED` and `RECOVERY_CODE_USED`. A login with a passkey
    is `SUPER_ADMIN_LOGIN_SUCCESS` and names the passkey as its target; a refused one is `SUPER_ADMIN_LOGIN_FAILED` with
    the reason as its error code.
- **Platform administrators have a login page of their own, and all it takes is a passkey** (identity-auth
  BRX-IA-FLOW-001, FLOW-005 and §12, super-admin BRX-SA-AUTH-003). `/auth/platform/login` has one button and asks nobody
  who they are: the browser offers the passkeys it has for this site. A challenge works once, within six minutes and in
  the browser that asked for it. Whatever is wrong, the answer is the same, and the platform audit says what it was.
  After 20 refused answers in 15 minutes one caller has to wait; nobody's account is locked.
  - A passkey belongs to a domain: the host name of the issuer, or a domain above it that the new setting
    `brix.identity-provider.platform-console.rp-id` names. A host whose `rp-id` is neither does not start. Whoever
    changes that name later makes every registered passkey useless; see
    [Passkeys belong to a domain](../guides/deployment.md#passkeys-belong-to-a-domain).
  - No login and no logout goes unrecorded: when the platform audit cannot take one, the answer is 503. A login ends
    when its passkey is removed.
  - Administrators are told by mail of every login, and of a session that was ended because its refresh token came twice
    (templates `platform.admin.notice.signed-in` and `platform.admin.notice.session-ended`). platform-identity sends
    them from its own audit events, after the login: a mail server that is down keeps nobody out. When it stays down for
    more than about three minutes, the mail is parked, and goes out when an operator replays it.
  - Strangers cannot fill the platform audit: when a host refuses more than 60 attempts within a minute, one more
    record, `further-refusals`, stands for all others of that minute, and only the log has each of them.
  - `IdentityAccountCapability.recordPlatformLoginRefusal(...)` and `recordPlatformSessionEnd(...)` put into the
    platform audit what the login page and the console's session see. An identity module without them refuses the call,
    so that nothing looks recorded that is not.
- **Platform administrators set themselves up with passkeys and recovery codes** (identity-auth BRX-IA-ONBOARD-001,
  BRX-IA-ONBOARD-003 and BRX-IA-CRED-004, super-admin §15.5). A setup link leads to `/auth/platform/setup#token=…`: one
  passkey or two, then ten recovery codes, which are shown once. Nothing is set up before the person says that the codes
  are stored, and then everything is, in one transaction: the passkeys, the hashes of the codes, the link that is used
  up, and at a first setup the active account and the end of the bootstrap. Whoever sets up again loses the passkeys and
  codes of before, and nothing else: a staff password and staff sessions stay as they are.
  - The page takes the token out of the address bar before it shows anything, and sends it once. A setup has to be
    completed within `brix.identity-provider.login.setup-timeout` (30 minutes). A page that is loaded again goes on,
    with other codes. A link that is opened again begins anew, and the tab that began before is told so.
  - Whoever has pressed the last button gets no other codes, also when its answer was lost: every further step first
    finds out whether that setup is complete, so the codes that the person has stored are the ones that work.
  - This page and the account page ask for a passkey with ES384 (P-384) first, then with EdDSA, ES256 or RS256. Newer
    security keys make ES384; the passkeys that Apple and Google keep are ES256. The order is a wish: Safari has a
    security key make ES256 all the same. A passkey keeps what it was made with, so a stronger one is a new one.
  - `IdentityAccountCapability.openPlatformSetup(...)`, `newPlatformRecoveryCodes()` and `completePlatformSetup(...)`
    are what the page asks the identity Owner. It checks the link, the person and the grant at both ends, and records
    every link that it refuses. An identity module without them takes no link.
  - A completed setup is told by mail (template `platform.admin.notice.setup-completed`), and each passkey that it ends
    is the new audit action `PASSKEY_REMOVED`.
  - An administrator who is disabled or revoked at the very moment in which they complete a setup stays so.
  - Every request to `/auth/**`, `/oauth2/**`, `/.well-known/**` and `/bff/**` has a trace ID of its own in the log
    context (`traceId`), and what the platform audit records of it has the same one. A caller's `traceparent` is not used.
- **A platform administrator who has no passkey left gets back in with a recovery code** (identity-auth
  BRX-IA-CRED-004 and BRX-IA-RECOVERY-001). `/auth/platform/recovery` takes the registered mail address and one code,
  and mails a link to a new setup. The link is good for one hour, and the setup asks for the same code first: whoever
  has only the code, or only the mailbox, gets nowhere. A code signs nobody in. The passkeys of before work until the
  new setup is completed; then they end, with the other codes and every platform session that was opened with them.
  - To do in a host: set `brix.identity.platform-admin-setup.setup-base-url` to the issuer and `/auth/platform/setup`.
    Without it, or without a mail server, the page says to try again later, and no code is used up; the host warns at
    its start when the address is not that one.
  - Whether the address or the code is wrong, or the code was used before, the answer is the same, and the platform
    audit says what it was. One caller can have 20 refused answers in 15 minutes, counted apart from those of the login.
    One link takes 20 wrong codes in that time, from however many browsers.
  - platform-identity's migration V010 adds the column `recovery_code_hash` to `sys_setup_token`. It changes nothing
    else, so the version before it still runs.
  - `IdentityAccountCapability.sendPlatformSetupLink(...)` is what the page asks the identity Owner, which sends no link
    unless it implements the method. The mail is the template `platform.admin.setup.recovery`.
- **Platform administrators look after their passkeys and recovery codes themselves** (identity-auth BRX-IA-CRED-002 and
  BRX-IA-CRED-004). `/auth/platform/account` shows what is registered and how many codes are left. There an
  administrator adds a passkey, up to ten, removes one, and gets ten new codes, which replace the ones of before once
  the person says that they are stored. The last passkey cannot be removed.
  - Whoever has only one passkey is reminded after every login to register a second one, and may pass the reminder over.
  - The page asks for the passkey again when the last login is more than five minutes old. A platform session that is
    open in the console is not enough.
  - Every change goes to the platform audit, and a mail tells the administrator. A platform session that was opened with
    a removed passkey ends within 15 minutes.
  - `IdentityAccountCapability` has `findPlatformAccount(...)`, `addPlatformPasskey(...)`, `removePlatformPasskey(...)`
    and `replacePlatformRecoveryCodes(...)`. They name the passkey that the person has just signed in with, and do
    nothing when it is not one of the account's any more. The mails are the templates
    `platform.admin.notice.passkey-added`, `platform.admin.notice.passkey-removed` and
    `platform.admin.notice.recovery-codes-replaced`.
- **An operator can have a setup link sent to a platform administrator** (identity-auth BRX-IA-RECOVERY-001), for one
  who has neither a passkey nor a recovery code left, or never finished their setup. `POST /actuator/platformsetup` on
  the management port takes the operator's own key, the administrator's registered mail address, a reason, and how the
  operator made sure of the person. The link goes to the administrator by mail, and the operator never sees it. See the
  runbook `docs/ops/platform-administrators.md`.
  - It is closed unless a host opens it: `platformsetup` in `management.endpoints.web.exposure.include`, and
    `management.endpoint.platformsetup.access: unrestricted`. A host that opens all its endpoints by default, with
    `management.endpoints.access.default`, opens this one, too. With more than one host, open it when all of them have
    this version: one of before records the request without the operator.
  - The operator's name, the reason and the confirmation are in the platform audit, in the column `context`, also when
    the request was refused. When they cannot be recorded, no link is sent and the answer is 503. Two requests are
    served at a time, and one more is answered 429.
  - The link works for 12 hours, once, and takes the place of the ones of before. The passkeys of before work until the
    new setup is completed.
  - `IdentityAccountCapability` has `sendPlatformSetupLink(OperatorSetupRequest)`. The event `IdentityAuditFactRecorded`
    has version 1.1.0 with two optional members: `operatorRequest`, and `targetName`, the name that a person gave their
    passkey. The mail that tells of a removed passkey names it now, and so does the audit. The operator's mail is the
    template `platform.admin.setup.operator`.
- **The platform console can run on its session at the BFF, and an outage is no sign-out** (frontend BRX-FE-AUTH-002 and
  BRX-FE-AUTH-003, identity-auth §12).
  - `createBffSessionAuthState({ sessionUrl, loginUrl, logoutUrl })` takes the platform's session too: its context is of
    the kind `platform` and names no tenant. The console's menu has the entry 账号安全, which leads to
    `/auth/platform/account`, and signing out ends at `/auth/platform/signed-out`.
  - When the session store or the database does not answer, `/bff/**`, `/auth/**` and `/oauth2/**` answer 503
    `temporarily_unavailable` with `Retry-After: 5`, and `/api/**` 503 `BFF_SESSION_UNAVAILABLE`. Before, it was 500. A
    browser on its way to a console lands on that console's error page.
  - To do in a host: `load()` rejects with `BFF_SESSION_UNAVAILABLE` when the BFF does not say within 30 seconds
    whether there is a session. Before, it said that there was none, and the console sent the browser to a login that
    could not work either. Say "try again later" instead. `logout()` rejects with `BFF_LOGOUT_FAILED` when the session
    may still be there, and leaves the console signed in. Both reject with a `BffError`, whose `status` is that of the
    BFF's answer. A console on the BFF needs the identity provider (`brix.identity-provider.enabled=true`): without it
    there is nobody to ask for a session, and `load()` rejects, with the status 404.

### 🔄 Changed

- **The setup code of a new installation has to be random, and the host takes it only for a short time** (super-admin
  BRX-SA-BOOT-003). Whoever has it decides who the first administrator is.
  - A host with `brix.platform.bootstrap.super-admin.enabled=true` does not start any more when the setup code is easy to
    guess: shorter than 32 characters, of fewer than 8 different ones, the same piece over and over, with a word of a
    placeholder such as `change` or `password` in it, or without two of these three: digits, small letters, capital
    letters. Before you upgrade, take one from `openssl rand -base64 24`, or set `enabled` to `false` when the
    installation has its administrator. Without a setup code the host starts, and nobody opens a session.
  - `setup-code-ttl-seconds`, 900 unless set, had no effect. Now it is the time after the host's start in which the code
    opens a session. Afterwards every code, right or wrong, gets 409 `platform-identity.bootstrap_setup_code_expired`,
    until the host starts again.
  - A session that was open when the bootstrap was switched off, or when the setup code was changed, creates no
    administrator any more: the host looks at both once it has started again.
  - `setupCodeExpiresAt` in the answer of `GET /api/platform/bootstrap/status` is the time at which this host stops
    taking the code, as long as the bootstrap is open. It was left from the last session before. The internal contract
    `brix.internal.platform.bootstrap-administration` is 4.1.0.
- **The platform audit says when the bootstrap was closed, and by whom** (super-admin §5, BRX-SA-BOOT-006).
  `BOOTSTRAP_CLOSED` is written with the setup of the first administrator, or the setup does not complete. Until now
  only their `IDENTITY_ACTIVATED` told it.
- **MUI 9 in `@brix-sdk/infra-adapter-ui-mui` and `@brix-sdk/shared-runtime-web`.** Both were on MUI 7. To do in a host
  or a plugin that uses MUI itself: move to `^9.6.0` with them, or a page loads two copies. Nothing changes for what takes
  its components from `useUI()`. The adapter keeps the contract where MUI 9 dropped a property (`paragraph` of Typography,
  `light` of Divider) and lets a screen reader hear the count of a badge, which MUI 9 hides.
  Its `Stack` lays out as the contract says now: a column unless the page asks for a row, with `fullWidth`.
  Dialogs, drawers, popovers, tooltips and messages keep the whole contract: a name, the focus, Escape, one call when they
  have opened or closed. They fit a screen of 360 pixels, and what opens at the mouse opens by a touch as well.
  Fields, selects and forms keep it, too: a `FormItem` names and describes the field inside, a `Form` passes its size and
  `disabled` on to all of them, a `Select` keeps its choice by itself and can be cleared. On a touch screen the text of a field
  has 16 pixels, so that a phone does not zoom in.
  Tables, menus, tabs and what shows a state keep it as well, and the adapter has no known gap any more. A style that a page
  gives is in pixels, not in MUI's units of eight; the names of icons that the platform uses all have a picture; the theme
  follows the host. On a phone a table moves sideways in its own box, and an entry of a menu is 48 pixels high.
  `body2` has the 14 pixels of native (it had 12), and the main button under the mouse is dark grey: `primaryDark` of the
  light theme was still a purple of an earlier brand.
  `createMuiUIAdapter({ tokens, styleNonce })` makes the adapter for a host: `tokens` replaces colours and sizes of its
  components, and `styleNonce` is the nonce of the page's Content-Security-Policy. The options that it had before are gone:
  give `tokens.primary` for `primaryColor`, `tokens.borderRadiusMedium` for `borderRadius`, and `theme` of `ThemeProvider`
  for `defaultTheme`. A field that a page asks for as large is 48 pixels high, and a label on the border has 12 pixels.
  `MuiDesignTokenResolver` gives texts the sizes that the native resolver gives: `titleLarge` is 24 pixels (it was 48).
- **The frame around the pages of a console takes its parts from the UI adapter.** `ProtectedLayout` of
  `@brix-sdk/platform-frame-web` drew its own buttons, menu and drawer. Now the menu of a phone is a drawer that takes the
  focus, keeps it, closes with Escape and gives the focus back, and so is the account card at the top right. That card had
  two entries without a page behind them, Notifications and Settings; they are gone, and with them `onNavigate` of
  `AppHeader`. The layout needs `useUI()`; without an adapter it drew buttons of its own.
- **The sign-in and setup pages are drawn with MUI.** The module `platform-hosted-login-web` takes `infra-adapter-ui-mui`
  in place of `infra-adapter-ui-native`. Its Content-Security-Policy stays as strict as it was, and no style is
  blocked any more: native wrote some without the nonce. The script is 253 KB compressed (it was 114).
- **A tenant out of use keeps its people out, and the statuses have the blueprint's names** (multi-tenant §1.2, §5.2 and
  §8.1). The check of every access token, the renewal of a session, the choice of a tenant at the login and the last
  step of a switch look at the tenant's status now, so its people are out from their next call on. Until now only the
  list of somebody's tenants did, and whoever was signed in stayed in. Nothing in the console takes a tenant or a member
  out of use yet.
  - A tenant is `PENDING_ACTIVATION`, `TRIAL`, `ACTIVE`, `DISABLED`, `ARCHIVED` or `DELETED`, and its people get in while
    it is `ACTIVE` or `TRIAL`. `SUSPENDED` and `TERMINATED` are gone.
  - A member is `ACTIVE`, `INVITED`, `DISABLED` or `REVOKED`, the names that the database has always taken. The code had
    others: a member with one of the last three could not be read, and the query that met them failed.
  - platform-tenant's migration V007 makes `SUSPENDED` in `sys_tenant` `DISABLED` and `TERMINATED` `DELETED`, and the
    database takes no name but the six after it. A row with any other name stops it: it names the first 20 and changes
    nothing, the host does not start, and it runs again at the next start. To find such rows before the upgrade, run
    `SELECT id, status FROM sys_tenant WHERE status NOT IN ('PENDING_ACTIVATION', 'TRIAL', 'ACTIVE', 'SUSPENDED',
    'TERMINATED')`. It takes the exclusive lock of `sys_tenant`, which every login and every call of a tenant's member
    reads, so those wait until it commits, also on hosts that are still running. Waiting for the lock, it stops after 10
    seconds.
  - The previous version runs on the new table, and cannot read a tenant or a member that is out of use: put those back
    into use before going back to it.
  - `GET /api/platform/tenants` takes the new names as `status` and answers 400 for the old ones:
    `platform-admin/platform-tenant-list-request` is 2.0.0. The `status` in its answer, and in that of a new tenant, is
    one of the six.
  - The same names are in `TenantStatus` of `@brix-sdk/runtime-sdk-api-web` and `@brix-sdk/runtime-sdk-api-mobile`, and
    in `PLATFORM_TENANT_STATUS` of `@brix-sdk/platform-admin-web`, whose text `summarySuspended` is `summaryDisabled`.
    None of the names that went was in a released package.
  - The internal contract `TenantAdministration` is 4.0.0, and platform-admin requires `>=4.0.0 <5.0.0`.
  - `TenantProvisioningService.suspendTenant` is `disableTenant`, and `terminateTenant`, which nothing called, is gone.
  - To do in a host with a `TenantAccessCapability` of its own: `findMembership`, `findMembershipByContext` and
    `findPrincipalshipByContext` find nobody in a tenant that is not `ACTIVE` or `TRIAL`, as `getActiveMemberships`
    does. Their answer does not say that the tenant is out of use, so nothing notices a host that lets its people in.
    Look it up at each call, as an answer that is kept keeps them in.
- **What the setup of an invited owner refuses has a category** (root BRX-RS-ERROR-007, BRX-RS-ERROR-012 and
  BRX-RS-ERROR-018).
  `FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException` is a `BrixException`. Its `code()` is the enum
  `IdentitySetupException.Code`, no longer a string in capitals, and each reason has a code of the form
  `invitee_setup.<reason>` and a category. It is made with a `Code` alone, and its message is that code. What the
  endpoints of platform-tenant and the platform console answer stays as it was, with platform-tenant's own codes.
  - Changed without a deprecation, under exemption EX-2026-024, as this SDK has never been released. Whoever compares
    the string compares the constant: `FIRST_OWNER_IDENTITY_NOT_FOUND` is `IDENTITY_NOT_FOUND`,
    `FIRST_OWNER_INVITEE_IDENTITY_NOT_ACTIVE` is `INVITEE_NOT_SET_UP` for an account whose setup is not finished,
    `FIRST_OWNER_INVITEE_IDENTITY_NOT_ELIGIBLE` is `INVITEE_ADMINISTERS_PLATFORM` for an active platform administrator,
    and both are `INVITEE_ACCOUNT_CLOSED` for an account that is locked or disabled. `NOTIFICATION_PROVIDER_MISSING`
    keeps its name, `FIRST_OWNER_SETUP_BASE_URL_NOT_CONFIGURED` is `BASE_URL_NOT_CONFIGURED`, and
    `FIRST_OWNER_SETUP_BASE_URL_INVALID` is `BASE_URL_INVALID`.
  - Whoever catches `BrixException` catches this one as well. Where nothing translates it, an endpoint answers by its
    category and no longer with 500.
- **Whoever administers the platform is invited to no tenant** (super-admin SA-8 and BRX-SA-TENANT-002, identity-auth
  BRX-IA-ONBOARD-002). Inviting an active platform administrator as a tenant's first owner, sending the invitation again
  and accepting it answer 409 `platform-tenant.first_owner_invitee_identity_not_eligible`. The console and the page of
  the invitation say to invite another address. Before, an administrator who was set up got the invitation. Whoever works
  in a tenant too has a second account for it. An installation from before may have an administrator in a tenant: the
  runbook `docs/ops/platform-administrators.md` finds them.
  - Somebody who is no administrator any more can be invited under the same address. An active account that lacks a
    password or an authenticator app, as that of somebody who only ever signed in to the platform with a passkey, gets
    the mail for setting both up first, as a new account does.
- **The bootstrap's session is opened at the BFF** (RFC-013; super-admin BRX-SA-BOOT-004, identity-auth
  BRX-IA-ONBOARD-004, root S-20). `POST /bff/bootstrap/session` takes the setup code, `{"setupCode": "…"}`, and answers
  `csrfToken` and `expiresIn`. The browser gets the cookie `__Host-brix-bootstrap-session` and never the session's
  token. `POST /api/platform/bootstrap/create-first-admin` takes the cookie and the header `X-Brix-CSRF`, and no
  `Authorization` header from a browser any more. `POST /api/platform/bootstrap/session` is gone.
  - Only this origin's own pages open a session, with a JSON body: a script sends the issuer as `Origin`, in lower case
    and without the scheme's own port, as browsers do. After 20 wrong codes from one address, an IPv6 network of `/64`
    counting as one, within the login's throttle window, 15 minutes unless the host sets another, the answer is 429.
  - A refusal is `{"error": "<code>"}` and no longer the runtime's answer with `errorCode`. The codes are those of the
    bootstrap owner, `origin_not_allowed` and `too_many_attempts`. Once the bootstrap is over, a wrong setup code still
    gets 400, and the right one 409, as long as the host takes the code; when it is switched off, every one gets 409.
  - The SDK has `BootstrapSessionCapability`, which `platform-identity` provides for the identity protocol surface. It
    is not for plugins. A host with the identity provider and an identity owner of its own has to provide it. The
    internal contract `brix.internal.platform.bootstrap-administration` is 4.0.0 and opens no session any more.
  - Once the bootstrap is over, `/platform/bootstrap` leads to the login of the platform console.
- **The first platform administrator sets up with a passkey too** (super-admin BRX-SA-BOOT-005 and BRX-SA-BOOT-006,
  identity-auth BRX-IA-ONBOARD-003). The mail of the bootstrap leads to `/auth/platform/setup#token=…`, no longer to the
  console's `/platform/setup?token=…`, and the bootstrap is closed by an administrator who has a passkey. A password
  with the code of an authenticator app closes it no more. See the runbook `docs/ops/super-admin-bootstrap.md`.
  - To do in a host: set `brix.identity.platform-admin-setup.setup-base-url` to the issuer and `/auth/platform/setup`.
    The setting `brix.platform.bootstrap.super-admin.setup-base-url` is gone.
  - Only the administrator who was created last can complete the setup. Creating another one takes the grant from the one
    before, who has not finished, and makes their links void. When the bootstrap closes, every link that it has sent
    ends with it.
  - The three endpoints of the old setup, below `/api/platform/auth/setup/`, are gone (see Removed), and
    platform-identity's migration V011 ends the links to a first setup that the version before has sent. Who has not
    finished it when the host is updated gets a new link from an operator, or is created again with another address.
    Where a host does not run migrations itself, run V011 before the host starts. V011 runs once: whoever goes back to
    the version before while the bootstrap is open, and updates again later, runs its `UPDATE` by hand before that.
  - As long as the bootstrap is open, do not run hosts of this version and of the one before on the same database: the
    one before still closes the bootstrap without a passkey, and the two may wait for each other's rows. Whoever goes
    back to the version before needs `brix.platform.bootstrap.super-admin.setup-base-url` again.
  - The mail template `platform.admin.setup.initial` has the variables `hours` and `time` besides `setupUrl`.
  - In the platform audit, `BOOTSTRAP_ADMIN_CREATED` and the bootstrap's `SETUP_TOKEN_ISSUED` name the new account
    (`IDENTITY`) as what they are about, and nobody as the one who acted. Before, the new account was the actor. The one
    who is replaced has a `SUPER_ADMIN_REVOKED`.
- **The platform puts the tenant before a plugin's keys, locks and file paths** (multi-tenant §10, T-14; standard-link
  plan item 21 of 22, D417). `StateStoreCapability`, `LockCapability` and `FileStorageCapability` took a name as it was,
  and the SDK's own examples left the tenant out: a plugin that did the same showed one tenant another's value. What a
  plugin gets from its context now works within the tenant of the call, the one its tables are held to. A key or a lock
  is `{tenant}:{plugin}:{key}`; a file is `{tenant}/{path}`, the same for every plugin of the tenant, so an event can
  carry a path.
  - To do in a plugin: take the tenant and your plugin's id out of your keys, and start each path with your plugin's id.
    Values under the old keys are not found any more; no plugin of either repository kept one.
  - A plugin uploads, copies to and deletes only the files below its own id (root BRX-RS-DATA-002), and reads any file of
    the tenant. A path with an empty name, `.`, `..` or a backslash is refused.
  - A call for no tenant, such as a task's, has names of its own under `platform`. Every operation fails outside a call,
    such as in `onStart`, `health()` or a thread of the plugin's own, and in a call under a cross-tenant policy.
  - To do in a host with an `AuthCapability` of its own: a tenant is a number. An endpoint refuses a caller whose tenant
    is not one, with 403 `endpoint.token_not_accepted`; until now the call ran as one for no tenant.
  - The host's own put no tenant before a name, so the plugin profile refuses the ways to them: a class that names one of
    the three and has `@Bean` methods or an annotation of Spring's, or is registered with Spring Boot
    (`noSharedStoreFromTheContainer`), and `CapabilityRegistry` (`noCapabilityRegistry`). An internal contract's provider
    gets none of the three either: the host does not start, with `internal_contract.owner_capability_refused`.
  - The host's own use of the state store, for sign-in, is as before.
- **A platform administrator's token is for no tenant** (super-admin BRX-SA-AUTH-001, BRX-SA-TENANT-002; standard-link
  plan item 20 of 22, D416). The host refuses one that names a tenant (`tid`), a member (`mid`) or a principal (`pid`),
  as it does a bootstrap session: 401 where a caller must sign in, and the log warns. An endpoint with `policyRef: platform-token` must declare
  `tenantContext.mode: forbidden`; with `optional` the host does not start. The platform signs no such token, and none
  of its endpoints declared `optional`.
- **The build refuses `@ManyToMany` and `@JoinTable`** (root 3.7.0, BRX-RS-DATA-024 item 1; standard-link plan point
  22a). Their table has no `tenant_id`, so the persistence adapter refused such an entity when the plugin started. The
  plugin profile says so in the build now. Map a link as an entity with its `tenant_id`. No module of either repository
  used one of the two.
- **An endpoint handler reads its caller, tenant and trace as a query handler does** (root §5.4, BRX-RS-MANIFEST-021;
  standard-link plan item 18 of 22, D414). `EndpointInvocation` has `caller()` (`CallerIdentity`), `scope()`
  (`InvocationScope`) and `trace()` (`TraceContext`), the types of `QueryInvocation`. The loose values they replace are
  gone, and so are `identityEmail()` and `tokenType()`, which no handler read. The trace was only an id before, so a
  handler could not hand it on as the root asks.
  - To do in a handler: `tenantId()` becomes `scope().tenantId()`, `actorId()` becomes `caller().principalId()`,
    `tokenRole()` becomes `caller().principalRole()`, and `traceId()` becomes `trace().traceId()`, which is always there.
    A test that makes an `EndpointInvocation` names the parts in their new order.
  - `TraceContext.traceId()` is new. An audit record of a platform operation always holds the id of the call's trace. A
    trace that a host's own `EndpointTracing` names in another form is not used: the call gets a new one.
- **The pages on hosts give the settings the code reads** (standard-link plan §11.1, point 45x-11). The deployment guide
  and Host Assembly set Kafka, Redis, files and plugins with 29 names that nothing reads, left out the relay, and
  showed a main class that never starts the runtime: a host made after them carried no message and ran no plugin. They
  now show what a host needs, what production adds (Kafka with TLS, 12 partitions, the management port, readiness) and
  the number each host needs for its ids. A test keeps the settings of the pages' examples to those the code reads.
- **A business plugin registers nothing with Spring Boot, and uses nothing that would** (root BRX-RS-MANIFEST-016;
  standard-link plan §11.1, point 45x-10). The platform's own plugins are still put together by Spring Boot, so the
  guard let `@AutoConfiguration`, `@Bean`, `ObjectProvider` and eight more types through in every plugin, and no rule
  looked at the registration: a plugin's server module could ship a Spring auto-configuration, and the host's container
  then made its objects past the manifest. Outside `io.brix.platform` two new rules of the plugin profile refuse both:
  `noSpringRegistration` the files (`AutoConfiguration.imports`, `ManagementContextConfiguration.imports`,
  `spring.factories`), `noSpringAssembly` the types. No business plugin of either repository did it.
- **The pages name only capabilities that exist** (standard-link plan §11.1, point 45x-9). The API overview, the
  capability page, the FAQ, the testing guide and the README described a cache, a message queue, a scheduler, adapters,
  packages and a test annotation the platform never had, and the state store and observability with methods they do not
  have. A test keeps the capabilities the pages name to the types of this repository. The guide for a move from 2.x is
  gone: it taught such names too, and what was right in it is in the guides. The site's sidebar no longer lists four
  pages that are not there. The evidence files of the v3.0.10 plans under `docs/runtime-shell` and
  `schemas/outbox-message-contract.v1.json` are gone; the event model page and the code hold today's envelope.
- **The console's audit query has the server's fields** (point 45x-9): `AuditLogQuery` has no `tenantId` and no `sort`,
  neither of which filtered or ordered anything.
- **A plugin that declares events or commands does not run on a host without a relay** (root BRX-RS-MESSAGE-010,
  BOOT-004; standard-link plan §11.1, point 45x-8). With `brix.outbox.relay.enabled` not set, its messages stayed in
  its outbox and nothing reached its handlers, and no log said so; only a BEST_EFFORT event left a warning when it was
  dropped. A host with such a required plugin now does not start, and one with such an optional plugin leaves it out
  with `event=module.not_loaded`; both name the messages and the setting. A command declared with `required: false`
  does not count: nobody provides it on such a host, so a submission fails at once as before.
  - A relay on a host whose persistence adapter gives no `OwnerCommandIdempotency` delivered events and left out
    commands without a word. Such a host does not start, as one without inboxes does not.
  - `PluginRuntimeManager` takes whether the host has a relay, `EventDelivery` its `CommandDelivery` (instead of
    `deliveringCommandsWith`) and `OwnerPersistenceUnits` the sender of BEST_EFFORT events (instead of
    `sendingBestEffortEventsWith`). The codes `OUTBOX_KIND_UNSUPPORTED` and `COMMAND_KIND_UNSUPPORTED` are gone: a
    message is an event or a command, and the delivery core takes both.
- **A command is named by the plugin that provides it** (standard-link plan §11.1, point 45t-6): `<pluginId>.<name>` in
  lower case, as a query is and as the contract generator already asked. A manifest that provides a command of another
  name, or sends one whose name has no plugin id, is refused, and so is such a `CommandType`. Rename the command in its
  contract file and in both manifests. The commands of Brix have such names.
- **A host that keeps an entity manager open for every request does not start** (root BRX-RS-DATA-028, BRX-RS-DATA-029;
  standard-link plan §11.1, point 45s-3). Spring Boot does so in a web host unless `spring.jpa.open-in-view` is `false`.
  The persistence adapter put such an entity manager aside before each unit of work and brought it back afterwards.
  That code is gone, and the adapter refuses a host with an `OpenEntityManagerInViewInterceptor` or
  `OpenEntityManagerInViewFilter` bean. Set `spring.jpa.open-in-view` to `false`, as the hosts and samples of the
  platform do already, and remove a bean of these types that is the host's own. A host that opens one another way, such
  as by a `FilterRegistrationBean`, starts, and every unit of work in such a request is refused. No entity of the
  platform's has a lazily loaded association that could miss it.
- **A host checks where its plugins keep their migrations** (standard-link plan §11.1, point 45s-2). Flyway only warned
  about a `data.migrationLocation` that is not on the class path, and the plugin's tables were not created. A location
  above another plugin's, such as `db/migration`, took in that plugin's scripts too, since Flyway reads every directory
  below it, and `/` took in the platform's.
  - A host does not start when a plugin's location is missing, or takes in the scripts of another plugin or of the
    platform; the message names both. A location without a script is fine. Give each plugin a directory of its own, such
    as `db/migration/<pluginId>`.
  - `create-brix` gives a new plugin that directory, with a README in it.
- **A host takes its migrations from the manifests on its class path, and does not start when one fails** (root
  BRX-RS-DATA-031; standard-link plan §11.1, point 45s-1). The database adapter kept an older way beside the manifests:
  a list of modules in the host's settings, each with its scripts under `db/migration/<module>`, and a dozen switches.
  At their defaults a failed migration was only logged. The host went on, and its check of the plugins' tables at start
  noticed a missing table or column, but no missing constraint and no data left as it was.
  - The `data.migrationLocation` of every plugin and platform module on the class path is migrated, in the order of the
    plugin ids, and then the platform's messaging tables. No module's migration may need another module's tables.
  - A migration that fails stops the host, even when it is an optional plugin's, and so does a script that changed after
    it ran. What ran before it stays, and once the cause is gone the next start goes on from there.
  - These settings under `brix.infra.database.migration` have no effect any more; remove them: `modules`,
    `locations-prefix`, `table-prefix`, `discover-from-manifests`, `messaging-tables`, `baseline-on-migrate`,
    `baseline-version`, `validate-on-migrate`, `out-of-order` and `fail-on-error`. The class behind them,
    `FlywayModuleMigrationProperties`, is gone. `enabled` stays; `false` leaves the schema to somebody else.
  - A host that used the list or `table-prefix` compares the names of its schema histories before its first start. A
    module's is `flyway_schema_history_<data.storageId>` now; it was `<table-prefix>` with the `storageId`, or with the
    listed module's name in underscores. Rename one that differs, or the module's scripts run again from the first.
    Before going back to the previous version, rename it back.
  - A module that only the list named needs a plugin manifest, and the plugin that goes with it. Of a module whose
    manifest names another `migrationLocation` than the list's, only the manifest's scripts run.
- **A plugin does not start with an entity on a table of messages** (root BRX-RS-MESSAGE-023; multi-tenant §6.1;
  standard-link plan §11.1, point 45r-3). The persistence adapter took an owner's entity on its own outbox or inbox for
  a custodian's record: it needed no `tenant_id`, and a row that named no tenant could be written without a bound one.
  That served the outbox and inbox entities of `platform-tenant` for a few days in October 2026; since then the runtime
  alone reads and writes these tables, with JDBC. An entity on another plugin's outbox passed as an ordinary table.
  Either could write a message past the checks of the event bus.
  - The platform keeps every table name it derives from the `data.storageId` of a plugin on the host's class path,
    whether that plugin needs the table yet or not: `<storageId>_outbox`, `_inbox`, `_command_idempotency`,
    `_command_outcome`, `_task_run` and `_endpoint_idempotency`. The adapter refuses an entity on any of them, the
    plugin's own or another's, and names the table and whose name it is. Rename a business table that has such a name.
- **A host's persistence unit maps only the entities of owners that declare `PersistenceCapability`** (root
  BRX-RS-DATA-027; standard-link plan §11.1, point 45r-2). The persistence adapter had the packages of the owners'
  entities scanned, and with them the packages that an `@EntityScan` named or, without one, those of the host's
  application class. An entity from there was mapped even when its artifact belonged to no plugin manifest, or to one
  that declares no persistence: no owner's checks at start saw it.
  - The adapter now names the classes itself, one by one: the entities, embeddables, mapped superclasses and converters
    in the artifacts of the owners' manifests. No package is scanned for entities any more, so an `@EntityScan`, a
    `ManagedClassNameFilter` and the place of the host's application class have no effect. A host with a Spring Data JPA
    repository of its own stops at start: Hibernate calls its entity "Not a managed type".
  - A host refuses to start while its persistence unit holds another entity all the same, by a mapping file or because
    the host makes the unit itself. The message names each entity and what is missing.
- **Hibernate reaches the database only inside an owner's unit of work, and only the owner's tables** (root
  BRX-RS-DATA-028, BRX-RS-DATA-040; multi-tenant §6.1; standard-link plan §11.1, point 45r-1). The persistence adapter
  let statements outside a unit of work through by the rules of an older guard: every insert, every statement that wrote
  a `tenant_id =` of its own, and nearly every `sys_` table without any condition; an entity written there was not
  checked at all. The same held inside a unit of work for a table that its owner does not map. No module of either
  repository did any of this.
  - A statement or an entity write outside every owner's unit of work now fails with
    `persistence.unit_of_work_missing`. `brix.tenant.isolation.violations` counts it with the owner `none` and the
    reason `outside-unit-of-work`; the reason `legacy-statement` and the owner `legacy` are gone.
  - Inside a unit of work, a statement or an entity write on a table that the owner does not map fails with
    `persistence.tenant_scope_violation`. For a statement this goes by its words and is the line behind the check of
    every repository at start, which keeps queries to the owner's entities.
  - A plugin does not start with a mapping that needs a table beside its entity's, for links or values: a
    `@ManyToMany`, any `@JoinTable`, a `@OneToMany` with neither `mappedBy` nor `@JoinColumn`. The tenant filter does
    not see such a table. Map the link as an entity with its `tenant_id`.
  - A host's own access through Hibernate, with repositories or an entity manager of its own or on a second
    persistence unit, has no owner and is refused as well. So is every access through Hibernate in a host that brings
    its own `OwnerPersistenceProvider`: such a host has no owner's unit of work of the adapter's.
- **A host refuses to start while its container holds a plugin's own Spring Data repository** (root BRX-RS-DATA-025,
  BRX-RS-DATA-026; standard-link plan §11.1, point 45p-3b). A repository that the container built worked on the host's
  own persistence unit, outside the plugin's units of work and the tenant they bind; only the architecture guard's
  plugin profile kept such a repository out of plugin code, at build time. The check of the next entry looks for them
  too: a bean that Spring Data built from a plugin's interface, a proxy of one, or a plugin's class that implements one
  by hand stops the host, and the message names each bean, its class and its plugin. A host's own repositories are not
  its concern: they have no entity to work on (the entry on the persistence unit above). A plugin gets its repositories
  from `PersistenceCapability`
  ([Repositories](../guides/backend-development.md#repositories)).
  - Spring Boot looks for repositories in the packages below a host's application class. A host whose class stands above
    a plugin's packages, such as `com.example` above `com.example.orders`, is refused as well: move the application
    class to a package of its own, or set `spring.data.jpa.repositories.enabled` to `false`.
- **A host refuses to start while it holds a plugin's own Spring controller or `@Scheduled` method** (root
  BRX-RS-MANIFEST-021, BRX-RS-MANIFEST-026; standard-link plan §11.1, point 45p-3a). Spring MVC served any controller
  bean beside the runtime's dispatcher, under no policy a manifest declares, and Spring's scheduling, wherever something
  switched it on, ran any bean's `@Scheduled` method beside the runtime's tasks; only the architecture guard's plugin
  profile kept them out of plugin code, at build time. Now every host checks its container once every singleton
  exists, before the web server takes a request: a bean whose class comes from a plugin's artifact, the one that
  packages the plugin's manifest or one the manifest lists under `modules`, and that is a controller or has a
  `@Scheduled` method stops it, and the message names each such bean, its class and its plugin
  (`PluginSpringBeanGuardAutoConfiguration`). The host's own controllers do not count. A plugin declares its endpoints
  and its tasks in its manifest instead ([Endpoints](../guides/endpoints.md), [Tasks](../guides/tasks.md)).
- **The relay no longer picks outbox rows by their reliability** (standard-link plan §11.1, point 45o-3). It claimed
  only `CRITICAL` and `STANDARD` rows, so a row written otherwise, such as `critical` in lower case or `BEST_EFFORT`,
  stayed pending, counted in the backlog but named in no log, and the later messages of its key went ahead of it. Now
  the relay claims such a row when it is due and parks it as `OUTBOX_INVALID_ROW`, logging `event=outbox.parked`; until
  then the later messages of its key wait behind it, as behind any other. A BEST_EFFORT event never goes through an
  outbox. On PostgreSQL the platform's outboxes refuse such a row, and so do the older outboxes of platform-tenant and
  platform-identity since point 45o-1: its migration names the first such rows, and the host does not start until SQL
  corrects or deletes them. An Owner's own outbox that a release before point 45o-2 adopted keeps the form it had, and
  so do the Owners' own tables on another database: there correct a parked row with SQL and replay it, or discard it.
- **The runtime adopts only the older messaging tables of platform-tenant, platform-identity and platform-audit**
  (standard-link plan §11.1, point 45o-2). On PostgreSQL the platform creates every Owner's messaging tables with its
  own migrations, each table with a history of its own (`brix_msg_history_{storageId}_outbox` and the like). A messaging
  table that was there without that history was adopted at the platform schema's version 1, whatever its form. Now only
  five are: the outbox and inbox of platform-tenant and of platform-identity and the inbox of platform-audit, each from
  its own Owner; these modules created them before the platform created such tables, and their own migrations give them
  the platform's form (point 45o-1). Any other messaging table that is there without its history is refused (root
  BRX-RS-MESSAGE-023, MESSAGE-026): its migration fails, names the table and changes nothing, and the host does not
  start. If the platform created the table and its history was lost, restore the history from a backup. Otherwise copy
  its rows elsewhere if they are needed, drop the table and start again: the platform then creates it, and the rows can
  be copied back. A database whose messaging tables the platform created or adopted before has their histories and needs
  nothing. Rolling back to the previous version would adopt a refused table again. The comment at the top of the
  platform's V1 scripts still says that an Owner's own table is kept; released scripts do not change. Other databases
  are unchanged: there the Owners bring their own tables.

- **The outboxes and inboxes of platform-tenant, platform-identity and platform-audit are the platform's tables**
  (standard-link plan §11.1, point 45o-1). These modules created their messaging tables with migrations of their own,
  before the platform created such tables, and the runtime adopts them at the platform schema's version 1. They differed
  from the platform's tables: defaults for the kind, the version, the reliability, the producer, the scope, the status
  and the times, a scope check that also allowed `GLOBAL`, no reliability check, another name for the outbox's primary
  key, indexes on the claim and on an inbox record's tenant that the platform does not have, and comments on
  platform-tenant's two tables. New migrations of these modules, one table each (platform-tenant V004 to V006,
  platform-identity V006 and V007, platform-audit V007), make them the tables the platform creates (root
  BRX-RS-MESSAGE-023, MESSAGE-026). Only the order of the columns stays: an outbox's `seq` comes last, and nothing reads
  or writes these tables by position. platform-tenant's V006 drops `platform_tenant_command_idempotency`, which an
  earlier command store wrote and nothing reads: once platform-tenant provides a command, the platform creates the table
  of that name itself. An outbox row whose scope is not `TENANT` or `PLATFORM`, or whose reliability is not `CRITICAL`
  or `STANDARD`, stops that outbox's migration, which names the first 20 such rows, until an operator corrects or
  deletes them with SQL; the runtime never writes such a row, and one an operator discards stays until the retention
  deletes it. To find them, run `SELECT message_id FROM platform_tenant_outbox WHERE scope NOT IN ('TENANT', 'PLATFORM')
  OR reliability NOT IN ('CRITICAL', 'STANDARD')`, and the same on `platform_identity_outbox`. A migration also stops
  when it waits more than 10 seconds for its table's lock; it takes no other table's. Either way that migration changes
  nothing, those before it stay, the host does not start, and it runs again at the next start. The previous version runs
  on the new tables, since the runtime writes every column.

- **Every command key keeps its fingerprint** (standard-link plan §11.1, point 45n-3). A key taken before the platform's
  messaging tables kept the request fingerprint made every later command with that key a duplicate, whatever its
  content. The platform schema v5 makes `request_fingerprint` of each provider's `{storageId}_command_idempotency` table
  required (its migration V3), so every later command is a duplicate or a conflict by its content (root
  BRX-RS-MESSAGE-014 items 2 to 4). A key taken before V2 has no fingerprint, and none can be made for it: V3 then stops
  and changes nothing, and the host does not start. V3 also stops when it waits more than 10 seconds for the table's
  lock. Either way it runs again at the next start. A running host's retention deletes such keys once they are
  older than the inbox retention (30 days by default); to delete them sooner, run
  `DELETE FROM {storageId}_command_idempotency WHERE request_fingerprint IS NULL` (a later command with a deleted key
  runs again, and the command that took it reads as unknown). A command whose key is taken, but whose holder the store
  does not return, fails its delivery, is tried again, and is parked while the holder stays missing, instead of being
  recorded as a duplicate that names no holder. A store of command keys returns the holder of every key it finds taken:
  `OwnerCommandIdempotency.holder()` no longer answers empty by default, and a `Holder` names its command and its
  fingerprint. Rolling back, a host of the previous version starts on a table that V3 changed, since Flyway ignores an
  applied migration newer than the host's own, and writes a fingerprint for every key; a host from before V2 writes
  none, and can no longer take a key.
- **The runtime derives a command's idempotency scope** (standard-link plan §11.1, point 45n-2). The provider took the
  scope of a command's business key from the command, so a sender could take a key again by naming another scope. Now
  the runtime derives it from the sender, the tenant and the command type (root BRX-RS-MESSAGE-014 item 1) and reads
  no scope from the command: a handler's `CommandEnvelope.idempotencyScope()` and `IdempotencyContext.scope()` are the
  command type. The generated clients always named the type, so nothing changes for them. A key that the string
  submission, removed below, took under another scope before the upgrade is not found after it; no caller in either
  repository named one.
- **The runtime fills in no partition key or event id** (standard-link plan §11.1, point 45n-1). An event whose
  `getRoutingKey()` was null or blank went out with its event id as the partition key. It is now refused in the publish
  call with `event.invalid` (`partition_key_missing`), whatever the reliability, before anything is written or sent. An
  event always has its time: when it was created (point 45t-4, in the Removed section). A message without its event
  id no longer takes its message id instead, and its kind, scope and reliability are read only as the runtime writes
  them, in capitals. So the relay parks an outbox row with a blank event id, or with the `GLOBAL` scope that the older
  outboxes of platform-tenant and platform-identity allow, as `OUTBOX_INVALID_ROW` when it claims it, instead of
  sending it; and the consumer parks a Kafka record like that, or one whose tenant is written as a string or whose
  other members are not strings, as `EVENT_ENVELOPE_INVALID`, instead of reading it. The platform's events and commands
  carry all of these, as written, so nothing changes for them.
- **A token names its tenant in `tid` only** (standard-link plan §11.1, point 45m-3). The host read a token's tenant
  from `tenant_id`, which the multi-tenant contract does not name; the issuer wrote it next to the contract's `tid` in
  actor and subject tokens, and alone in the platform administrator's view token. The issuer now writes `tid` only,
  the host reads the tenant from `tid` and nothing else, and a bootstrap session that names a tenant in `tid` is
  refused. Actor and subject tokens issued before carry `tid` too, so nobody is signed out; a token that names its
  tenant only in `tenant_id` names none.
- **A token names its identity and that identity's token version, an actor's or a subject's its context, and a host
  verifies tokens only with the identity and the tenant module** (standard-link plan §11.1, point 45m-2). The host
  skipped the check that a new password ends the tokens issued before it when a token had no `tv` or its `sub` was no
  number, and the check that a disabled member or principal ends theirs when an actor's or a subject's access token
  had no `cid`. Without the identity or the tenant module it skipped them for every token, without a word. Such tokens
  are now refused like any other invalid token: a token without `tv`, or whose `sub` is no number, unless it is the
  bootstrap session, which no identity stands behind; and an actor's or a subject's access token without `cid`. A
  host that verifies tokens without either module does not start (see `JwtValidator(JwtProperties)` under Removed).
  The tokens the platform issues carry these claims, as before.
- **A token names its type, and every token but the identity token its role** (standard-link plan §11.1, point
  45m-1). The host read a token without `token_type` as an access token and one without `role` as an actor's: a
  signed token that named neither but carried an actor's audience and scope passed as an actor's access token, and the
  identity token, which names no role, reported `actor`. A type or a role the host does not know escaped its token
  filter as an exception. Such tokens are now refused like any other invalid token, and the call goes on without a
  verified caller: a token without `token_type`, with a type or a role the host does not know, or without `role` when
  it is no identity token, and an identity token that names a role. For an identity token,
  `AuthenticatedPrincipal.getTokenRole()` is `null` and `CallerIdentity.principalRole()` empty, where both said
  `actor`; platform-auth's `TokenType.fromValue` and `TokenRole.fromValue` no
  longer read `null` as `ACCESS` and `ACTOR`. The access and bootstrap tokens the platform issues name both, and the
  identity token its type, as before; the OIDC ID token, which is no bearer token, names neither and is refused, as
  before.
- **A handler gets no request header** (standard-link plan §11.1, points 45l and 45u-6). `EndpointInvocation.headers()`
  held every header of the call but credentials and trace headers: among them `x-forwarded-for` and `x-real-ip`, which
  the caller or a proxy writes, and the runtime's own `x-auth-*`; a `setup-token` entry got `Authorization` as well. It
  is gone. What a handler may know of the call comes typed, as the runtime verified it: `caller()`, `scope()`,
  `access()`, `trace()`, `allowedActions()` and `callerAddress()`. A handler that read a header reads the typed value
  instead: platform-tenant's acceptance of a first owner's invitation reads `allowedActions()`. The platform's setup
  entries take their one-time token as a field of the request, from the query string or the body, as they did before.
- **A schema's `\s` is ECMA-262's white space, as JSON Schema says** (standard-link plan §11.1, point 45k-4c). In a
  `pattern`, `\s` matched only the six ASCII white-space characters, as Java reads it, so `"pattern": "\\S"` let a
  value of full-width spaces (U+3000) through: the platform's login took such a `loginId` and answered 401
  `AUTH_INVALID_CREDENTIALS` instead of 400. Both validators, for endpoint requests and for event payloads, now read
  `\s` as JSON Schema says, the ECMA-262 way: tab, vertical tab, form feed, U+FEFF, every Unicode space separator
  (such as U+00A0 and U+3000) and the line terminators LF, CR, U+2028 and U+2029; `\S` is any other character. A
  request or a payload that a pattern now refuses breaks the rule `pattern`, as before.
- **A request with text PostgreSQL cannot store is refused with 400** (standard-link plan §11.1, point 45k-4b). A
  string with the character U+0000 answered 500 `persistence.data_integrity_violation` once a handler stored it.
  Half of a surrogate pair, such as `\ud800`, was stored as `?` while the answer showed it as sent. The runtime now
  refuses both when it checks the request, before the handler runs: `endpoint.invalid_request`, rule `type` at the
  string, in the body, a query parameter or a path variable. A member name with one breaks the rule `propertyNames`,
  at the object that has it. A whole pair, such as an emoji, is text as before.
- **A refused request's violations name only what its schema declares, and each once** (standard-link plan §11.1,
  point 45k-4a). In the `violations` of `endpoint.invalid_request`, a member name that the request schema, and the
  schemas it refers to, do not declare is written `*`, as in an event payload's violations (root
  BRX-RS-MESSAGE-033 item 4). Such a name is a map's key or a member the schema does not take. A violation is listed
  once, however many members break its rule there. `{"a": 1e5000, "b": 1e5000}` now gets one violation, path `/*`,
  rule `type`, where it got two that repeated the caller's names. Members the schema declares are written as before.
- **An endpoint answers in JSON, whatever the caller's `Accept` says** (standard-link plan §11.1, point 45k-2c). The
  host answered a call once its handler had run and its writes had committed, and only then let the caller's `Accept`
  header choose the answer's type. A caller that asked for a type the host has none of, such as `image/png`, got 406
  for a call that had done its work; a refused call got 406 too, or a 401 without a body when the header could not be
  read, such as `Accept: foo`.
  - Every answer with a body is `application/json`: the handler's, a replayed one, a refusal or a failure, and what a
    host's own `PluginEndpointDispatcher` answers. An answer without one, a `204`, has no content type. It is the
    rule the host answers what Spring refuses by since point 45j-4.

- **An endpoint handler is a class that names its request type** (standard-link plan §11.1, point 45k-2b-3). The
  runtime read the request into the type a handler's class named in its own `implements` clause, and handed the JSON
  object to any other handler: a lambda, one that named `Object`, and one that named its type only through a
  superclass or an interface, which then failed with a `ClassCastException`.
  - `EndpointHandler` is no longer a `@FunctionalInterface`. A handler is a class that names `I`, in its
    `implements` clause or through a superclass or an interface, as Jackson resolves it. `Void` names a request without
    parameters, `JsonNode` or `ObjectNode` the checked request object itself.
  - A plugin or a platform operational module whose handler's class names no `I`, such as a lambda or a method
    reference, or names `Object`, does not start. The message names the endpoint and the handler's class.
  - A handler that names `I` through a superclass or an interface gets its request as `I`.
  - platform-tenant's `TenantSessionHandler` names `Void`, as platform-admin's handlers without parameters do.

- **A dispatcher has one way in, and a request body is read once** (standard-link plan §11.1, point 45k-2b-2). The
  runtime read a JSON body twice, with the host's mapper and again with every decimal digit, and its dispatcher took a
  body read already through three more `invoke` methods, which only tests and a host's own dispatcher used.
  - `PluginEndpointDispatcher` has one `invoke`, which takes an `EndpointRequestBody` not read yet and a receiver for
    the call's trace id. The `invoke` methods that took a body read already, and their defaults, are gone; a host's
    own dispatcher implements the one that is left.
  - `EndpointRequestBody` has one method, `read()`, which reads the body into a tree that keeps every decimal digit.
    `value()`, `exact()` and `EndpointRequestBody.read(Object, Supplier)` are gone.
  - The JSON text `null` is a body that is not an object, as a list or a number is: a `POST`, `PUT` or `PATCH` with it
    is answered 400 `endpoint.invalid_request` (`$`, `type`). It was taken for a request without a body.

- **Every endpoint names both its schemas, and the runtime checks every call against them** (standard-link plan
  §11.1, point 45k-2b-1). A blank schema reference, or a schema the class path did not hold when a call came, left that
  side of the call unchecked, and the check for a secret or credential in a replayed answer skipped a schema it did not
  find.
  - `EndpointContract` refuses a blank request or response schema reference. `EndpointContract.none()`,
    `EndpointContract.timeout(String)` and the `EndpointRoute` constructor without a contract are gone; a route without
    a contract is refused.
  - An endpoint starts only when its schemas, and every schema they refer to with `$ref`, are on its class path. The
    message names the schema that is missing.
  - A call that meets a schema that is not there fails before its handler runs, with 500 `platform.unknown` and the
    schema named in the log. Only a route the runtime did not start can meet one.
  - `ReplayableAnswers.fieldNotKept` throws `IllegalStateException` for a schema that is not on the class path, where
    it found no secret in it before.

- **An endpoint handler has one shape, and starts only with its schemas** (root §5.4; standard-link plan §11.1, points
  45k-2a and 45u-4). `EndpointHandler<I, O>` was `O handle(I request)`. Such a handler got the request as the host read
  it and answered as it chose: the runtime checked neither against the schemas the manifest names, and started the
  endpoint whether those schemas existed or not.
  - `EndpointHandler<I, O>` is `CompletionStage<O> handle(EndpointInvocation<I> invocation)`. A handler of the old shape
    does not compile any more: name the request's type as `I`, take an `EndpointInvocation<I>`, return a completed
    stage, and let the manifest's `response.status` say the status. `TypedEndpointHandler`, the name of this shape while
    both stood side by side, is gone: implement `EndpointHandler` with the same type arguments.
  - Build every plugin again. A handler of the old shape built with an earlier SDK starts, and every call to it fails; a
    plugin built on `TypedEndpointHandler` fails at its start with a `NoClassDefFoundError`.
  - An endpoint that answers `204` names its response schema too, an empty one, and does not start without it on the
    class path. A handler of such an endpoint started without it before.
  - A platform operational module binds factories of the same `EndpointHandler`, and its endpoints are held to the same
    rules as a plugin's.
  - A `ClassCastException` thrown inside an old handler was answered 404 `endpoint.not_found`: the dispatcher took it
    for a handler that did not fit the request. Thrown inside a handler now, it is answered as any unexpected failure
    is, 500 `platform.unknown` with the cause in the log.
  - The guides and examples write such handlers: the quick start, the first plugin, plugin development, the hello and
    the CRUD example. The endpoints guide's section on the handlers written before 3.3.0 is gone.
- **Every endpoint of `platform-admin` has its request and its answer checked against their schemas** (standard-link
  plan §11.1, point 45k-1). Three of them read their requests themselves, and the schemas its manifest named for them
  did not exist: the bootstrap status, the installation quota and the platform audit list. Their handlers are typed now:
  the runtime checks each request before the handler and each answer after it, as for every other endpoint, and every
  schema is there.
  - A request that breaks its schema is answered 400 `endpoint.invalid_request` with its violations. It was
    `platform-admin.audit_query_invalid` for an audit query with a tenant filter, a result other than `SUCCESS` or
    `FAILURE`, a size below 1 or an actor that is no number. A member or a parameter that the schema does not know is
    refused too, and so are an audit query sorted otherwise than newest first and a parameter given twice.
  - Some requests the handlers took or answered otherwise are refused the same way, 400 `endpoint.invalid_request`. A
    value of another type, such as a number where the schema has a text, was read as its text. An empty parameter of
    the audit list, such as `page=` or `result=`, counted as left out, and an empty `tenantId=` was not refused; an
    empty `action=` still filters nothing, and an empty time is `platform-admin.audit_query_invalid`.
  - `platform-admin.bootstrap_request_invalid` is gone. `platform-admin.audit_query_invalid` is left for a time the
    handler cannot read and a range that does not end after it starts.
- **What Spring refuses keeps its status, is answered in JSON and costs the log one line** (standard-link plan §11.1,
  point 45j-4). The platform's `GlobalExceptionHandler` had a method for each refusal it knew of and took any other for
  a failure of the host's. One it did not know is that of an `Accept` header that no answer fits: each such request of
  any caller, signed in or not, left an error with its trace in the log, up to 133 lines, and was answered without a
  body, 500 when the header could not be read. The handler now keeps the status and the headers of every exception that
  knows them, Spring's `ErrorResponse`, and answers in JSON whatever the `Accept` header says. In a Spring controller a
  part that is missing from a multipart body is now answered 400 too; it was 500.
  - A method or a content type that nothing takes is answered 405 or 415 with `PLATFORM-V-001` and the header `Allow`
    or `Accept`, which name what would be taken. The code was `PLATFORM-S-001`, that of an internal error.
  - The message is Spring's, such as `Required parameter 'page' is not present.`, but for a parameter of the wrong
    type and for a controller's own `ResponseStatusException`: those have the message of their code.
  - A controller's `ResponseStatusException` of 500 and above is logged as an error with its trace; it was a warning
    without one.
- **The host no longer reads a caller's form to look for a tenant in it** (root BRX-RS-MANIFEST-022). A filter of
  `platform-common-starter` took one from the header `X-Tenant-Id`, or else from a parameter `tenantId`, and kept it,
  `default` when there was neither, where only code that nothing called read it. The tenant of a call comes from the
  caller's verified session, as before. But to look for the parameter the servlet container read the form of every
  caller before any access check, and waited for it up to `brix.runtime-shell.request-body-timeout`. An endpoint now
  answers a caller without a token at once, whatever form it announces, and then drops the form as it drops any body
  that was not read. Spring still reads multipart bodies and forms sent with `PUT`, `PATCH` or `DELETE` first, see
  [Host settings](../guides/endpoints.md#host-settings-and-meters).
- **A query or a multipart body that cannot be read is refused where it is first needed** (root BRX-RS-MANIFEST-022).
  With that filter Tomcat answered such a request itself, 400 or 413 through the host's error page, before anything
  else of the host saw it. An endpoint now answers a query that cannot be read, such as `?a=%zz`, 400 with
  `endpoint.invalid_request` and one violation, path `$`, rule `query`, and only once the call has passed its access
  checks. The platform's `GlobalExceptionHandler` answers a multipart body 413 with `PLATFORM-V-002` when it is longer
  than the `spring.servlet.multipart` limits or Tomcat's for parts, and 400 with `PLATFORM-V-001` when it is broken. It
  answers the same way when a Spring controller asks for a parameter and the query, or the form sent with `POST`,
  cannot be read, and logs a warning for each. When it is the host that cannot keep the parts, because its disk is full
  for example, the answer is 500 and the log has the error. An entry that asks for no parameter answers as if the query
  were in order. A host with a `PluginEndpointDispatcher` of its own reads the `EndpointRequestBody` with `read()` for
  every call it lets through, also for a `GET`: a query that cannot be read is reported there.
- **Every version and every version range in a manifest is read by one rule, Brix Range v1** (root BRX-RS-CAP-007 to
  CAP-010). A version is `<major>.<minor>.<patch>` with an optional prerelease label. A range is an exact version, or a
  lower and an upper bound with one space between them, such as `>=1.2.0 <2.0.0`. The manifest schemas, their checks
  and the runtime had each read them their own way: `01.2.0`, a range whose bounds are the wrong way round and a range
  without an upper bound all loaded, and the last failed only where the runtime first compared it, for an event perhaps
  at its first delivery. A host with such a text in a `plugin-manifest.yaml` or a `platform-operational.yaml` does not
  start, and the failure names the field.
  - A prerelease fits only a range that names a prerelease of the same release. The runtime had ignored the label, so
    `>=1.0.0 <2.0.0` took `1.1.0-rc.1`. An event or a command of such a version is parked.
  - An event or command whose version does not read is parked at its first delivery. It had been tried again until its
    attempts were used up.
  - The `schemaRef` of a command and of an event ends in its released version, as a query's had to:
    `brix://schemas/<module>/<name>/<version>`. The `version` of a published event is that one; another was refused only
    when the host started, not when the plugin was built, and left out a plugin the host does not require. It stops the
    host now, as every other fault in a manifest does.
  - A manifest that is refused names its plugin, and a message that its subscription can never take is logged with the
    reason, in `event=event.refused`.
  - `create-brix` takes a version and a range by the same rule, and `--runtime-range` holds `--runtime-version`.

  All of them are tested with the same file, `platform-devtools/schemas/brix-range.v1.vectors.json`. See
  [Versions and version ranges](../guides/plugin-development.md#versions-and-version-ranges).
- **A plugin starts only on a runtime it supports** (root BRX-RS-CAP-012, CAP-016). The host did not look at
  `runtime.supportedRange`, so a plugin for a later runtime started and failed wherever it used what the host lacks. The
  host now compares the range with the `runtime-sdk-api` it carries: one that requires the plugin does not start,
  another leaves the plugin out, with a message that names both. `runtime.compiledAgainst` lies in the range too.
- **A host that leaves a plugin out runs as if it were not installed, and says so** (root BRX-RS-HOST-008, BOOT-012).
  An optional plugin that could not start was left out, yet the host still bound its internal contracts and still read
  its events and commands, which it could not deliver; and nothing but a line in the log said that it was missing.
  - The host subscribes to nothing for the plugin and provides none of its commands: a sender on that host gets
    `command.provider_missing`. The messages wait in Kafka for a host that runs the plugin. What is parked for the
    plugin is listed, replayed and discarded on such a host only.
  - What the plugin published before is still delivered, and a sender still reads what became of a command it sent; one
    that is parked reads as `QUEUED` where the plugin is left out. When two plugins declare one event type, the one that
    runs is its publisher.
  - The others are judged again without it, also when it fails only in its own start: a plugin that requires one of its
    commands or queries is left out too, or stops the host when the host requires it.
  - The internal contracts of a plugin that is left out before it starts are not bound. An operational module that
    requires one of them fails too, and the host does not start when it requires that module: name the plugin in
    `brix.runtime-shell.required-plugins`, and the failure says why the plugin does not start.
  - A host that requires no plugin could ask for the subscriptions before it had found its plugins, and then consumed
    nothing until its next start. It waits for its plugins, as every other host does.
  - The gauge `brix.module.loaded` is 0 for a module that was left out and 1 for one that runs, the log names it in
    `event=module.not_loaded`, and the host's health lists an operational module that was left out as `STOPPED`. Alert
    on the gauge. A host that builds `HostBootstrapCoordinator` itself hands it a `ModuleMetrics`.

  See [A Plugin the Host Leaves Out](../guides/deployment.md#a-plugin-the-host-leaves-out).
- **A subscription that was away for long goes on with what its topic still holds.** Kafka forgets the position of a
  consumer group that nobody used for seven days (the broker's `offsets.retention.minutes`). The subscription of a
  plugin that no host had run for that long then counted as a new one, and what had waited for it was skipped. It starts
  with the oldest message of its topic now, its inbox skips what it has handled, and the log says so in
  `event=kafka.group_position_lost`. A subscription that is registered for the first time still starts from then on.
- **What an operator discards stays discarded.** `DELETE /actuator/events/{subscription}/{eventId}` let the message go
  and left no trace with its subscriber. When the message arrived again, because its publisher's outbox sent it again
  for another subscription or the subscription read its topic again, the handler ran after all, and a command's sender
  read `SUCCEEDED` in place of `DISCARDED`. The subscriber's inbox records the discard now, and skips the message.
  - A discard is refused with `409` and `MESSAGE_DISCARD_UNRECORDED` while the subscriber cannot record it, and with
    `503` while Kafka does not give the record back; the message stays parked. Both held for commands only, the first
    with `COMMAND_DISCARD_UNRECORDED`. A message whose content the subscriber's tables can never hold is let go without
    a record: it could not have been handled either.
  - Republishing no longer brings back a message that was discarded by mistake: its publisher has to publish the change
    anew. A subscription without an inbox remembers no discard.
  - A message discarded before this version has no such record. Do not republish it: look for `MESSAGE_DISCARDED` in the
    platform audit of the last 28 days. While hosts of two versions run, discard at one of the new version.
- **The runtime's artifacts say their version themselves** (root BRX-RS-CAP-016, HOST-017). An operational module's
  `runtime.supportedRange` was compared with the setting `brix.runtime-shell.runtime-version`, which could say anything
  (see Removed). It is compared with the `runtime-orchestrator` the host carries. `runtime-sdk-api` and
  `runtime-orchestrator` say their version in `META-INF/brix/<artifactId>.properties`, written by their build; a host
  that carries none or two of one does not start.
- **A manifest names every policy, and only policies the runtime knows** (root BRX-RS-MANIFEST-017, MANIFEST-018,
  MANIFEST-026). A policy left out had stood for a default, and most names the runtime did not know passed without a
  word. A host with either in a `plugin-manifest.yaml` or a `platform-operational.yaml` does not start, and the failure
  names the field. The sections `authentication`, `authorization`, `tenantContext`, `timeout` and `idempotency` of an
  endpoint take only the fields below; `authorization.policyRef` and `tenantContext.source` are gone.
  - `authentication.policyRef`, always, with the `mode` it belongs to. `identity-token` is new: the identity a login has
    just verified. `authenticated-user` is gone: it took staff and end users alike, so no tenant's endpoint may name it
    (multi-tenant BRX-TENANT-AUTHZ-012); name `tenant-actor` or `tenant-subject`. `mode: anonymous` goes with
    `approved-anonymous`.
  - `authorization.resourcePolicyRef`, always: `granted-scope` with `permissions` and `decision`, which go together;
    without permissions `public-data`, on a `GET` only, or `request-credential`.
  - `tenantContext.sourcePolicyRef: authenticated-tenant` with the modes `required` and `optional`. Only
    `platform-tenant` may name a registered cross-tenant access, with `forbidden`. That mode no longer goes with the
    token of a tenant's user, whose every call such an endpoint refused.
  - `timeout.policyRef`, always, and `idempotency.retentionPolicyRef` with `mode: required`. An endpoint that is
    `not-applicable` names no retention and no write contract.
  - `scopePolicyRef: event-envelope` on an event subscription, `authPolicyRef` on an external service, and
    `data.migrationLocation`, a path without blanks, in `data`.

  See [Who may call](../guides/endpoints.md#who-may-call).
- **The host serves an endpoint without a verified caller only when the platform has approved it** (root
  BRX-RS-SECURITY-001). Any manifest could open an endpoint to everybody with `authentication.mode: anonymous`. The host
  now compares every endpoint whose mode is not `required` with the list `ApprovedOpenEndpoints` of
  `runtime-orchestrator`, by module, id, method, path and mode, and does not start when one is missing there. The list
  holds one of the platform administration's: the bootstrap status.
- **The FIRST_OWNER acceptance takes the identity token only.** `POST /api/tenant/first-owner-invitations/accept` also
  took an actor access token, which no caller sends: the login transaction accepts the invitation with the identity token
  it has just obtained (multi-tenant BRX-TENANT-ENTRY-005). Any other token gets 403 `endpoint.token_not_accepted` before
  the handler.
- `EventInvocation.publisher().publisherPolicyRef()` is the subscription's policy, such as `sample-orders-owner`. It was
  always `null`.
- **A capability has one name: the full name of its contract's type** (root BRX-RS-CAP-005). Under
  `capabilities.required` and `capabilities.optional` a manifest names `io.runtime.sdk.capability.PersistenceCapability`,
  or a platform module's contract the same way. The runtime also took the simple name, the `name` an adapter gives its
  implementation, and any of that implementation's aliases, so one capability could be declared under several names and
  whether a plugin started depended on the host's adapters. A manifest with such a name does not load: the failure names
  the entry, and `plugin-manifest.schema.json` gives the form. `PluginRuntimeDescriptor.isRequiredCapability` and
  `isOptionalCapability` take only the capability's type.
- **The capability registry holds a capability under its own contract only.** A host with an `AuthCapability` also
  registered it under that interface's older name, which is gone (point 45v-8). Ask the registry, or a
  `PluginContext`, for `AuthCapability`.
- **A plugin's manifest and its code match both ways** (root BRX-RS-MANIFEST-003, MANIFEST-011, MANIFEST-017,
  MANIFEST-026). The runtime had let three mismatches pass:
  - A manifest that lists a `plugin-server` module, in an artifact that publishes no `BrixPlugin`: its migrations ran,
    and nothing served what it declares. A host with one on its class path does not start, and the failure names the
    file; the Architecture Guard's plugin profile fails the module's build. Name the plugin's class in
    `META-INF/services/io.runtime.sdk.plugin.BrixPlugin`. The manifest of a plugin without a server, such as a UI-only
    one, needs no provider.
  - An endpoint for which `configure` binds no handler factory: its path answered 404. The plugin does not start, as
    with an event subscription, a command, a query or a task without its factory, and neither does a host that requires
    it.
  - A handler factory bound under the endpoint's `endpointId`. `bindEndpointHandlerFactory` takes the `handlerId` that
    the manifest names.
- **A plugin's event bus is only its own, and a host has none.** The host's direct bus is gone (see Removed). A
  plugin that requires `EventBusCapability` is satisfied only by its own Owner bus, which the persistence adapter
  gives every owner whose manifest declares it: the startup checks no longer count one in the capability registry,
  and `PluginContext` never hands out another. Every host refuses to start while it holds an `EventBusCapability`
  bean that plain injection can take, whichever adapter brings it, and names the bean
  (`HostEventBusGuardAutoConfiguration`); the owners' buses take their qualifier and do not count. A host drops
  `io.runtime.sdk.capability.EventBusCapability` from `brix.capability.required`: a host that still names it refuses
  to start and says to remove it (standard-link plan D249, D259).
- **Kafka is the transport of every host.** `brix.outbox.relay.transport` now defaults to `kafka`, and the Kafka
  adapter provides the relay's transport and the subscriptions' consumers when the property is not set.
  `InProcessEventTransport` left `runtime-orchestrator`'s main jar for its test jar (`<type>test-jar</type>`,
  `<scope>test</scope>`): it is a test double for automated tests. A host set to `in-process` no longer starts. The
  relay says why: `brix.outbox.relay.transport=in-process: the in-process transport is a test double for automated
  tests and no host has it`. A test that runs on the double registers it as the `OutboxTransport` bean and sets
  `brix.outbox.relay.transport=in-process`. A host that relied on the old default sets nothing more and needs the
  Kafka adapter and a broker, locally too. See [Event model](../concepts/event-model.md#transports).
- **Persistence failures answer at the status of their category.** Every code of `PersistenceCapabilityException`
  declares its category: `persistence.unique_constraint_violation` is `CONFLICT` (409),
  `persistence.optimistic_lock_conflict` and `persistence.lock_timeout` are `ABORTED` (409),
  `persistence.entity_not_found` is `NOT_FOUND` (404), `persistence.unavailable` is `UNAVAILABLE` (503) and
  `persistence.timeout` is `DEADLINE_EXCEEDED` (504); `persistence.data_integrity_violation` and the six codes of a
  defect say `INTERNAL` (500). They all answered 500 before, with the same codes. An endpoint's meters count them as
  `conflict`, `not_found`, `unavailable` or `deadline_exceeded` instead of `failed`, and a 409 or 404 no longer marks
  the call's span as an error. A command handler that raises `persistence.unique_constraint_violation` or
  `persistence.entity_not_found` itself, for instance from `saveAndFlush`, now rejects its command with that code;
  found at the commit, after the handler returned, either is retried and then parked as before. The other codes are
  retried as before, and `persistence.unavailable` is still waited for. A test freezes each code's category.
- **A unit of work past its deadline fails with `persistence.timeout`, whichever layer notices** (root
  BRX-RS-DATA-042, BRX-RS-ERROR-018; standard-link plan queue item 41, D272). Once an owner's unit of work is past its
  deadline, a persistence failure that no more specific code describes is `persistence.timeout` (`DEADLINE_EXCEEDED`,
  504); before the deadline it is still `persistence.failure` (`INTERNAL`, 500). Such a unit of work fails where the
  passed deadline is first noticed, and only two places said so: Spring, which refuses to create a JPQL query, and the
  database, which cancels a statement. A statement Hibernate prepares, as for a save, a `findById` or a flush (before
  a read-only section, for a callback before the commit, at the commit), and a derived query, whose refusal Spring
  Data wraps as if its JPQL were wrong, were `persistence.failure`, which an endpoint answered 500 where it now answers
  504, and which `brix.persistence.owner.failures` now counts as `persistence.timeout`. The deadline is the one the
  unit of work was started with, an endpoint's or a delivery's, or else the owner's transaction timeout, counted from
  just before the transaction begins. A more specific code stays what it was, `persistence.unavailable` too, and a
  handler's own exception passes unchanged. Deliveries and commands retry the timeout as they retried the failure, and
  a task's failed run records it. A client retries a 504 with the same idempotency key.
- **A unit of work that asks for its first connection only after its deadline fails with `persistence.timeout`** (root
  BRX-RS-DATA-042, BRX-RS-ERROR-018; standard-link plan queue item 41, D272). A unit of work takes a connection for its
  first statement, so a handler that does something slow before that statement, such as a call to an outside service,
  may ask for one when its time is already up. It is refused at once, as before, but the refusal is now
  `persistence.timeout` (`DEADLINE_EXCEEDED`, 504) where it was `persistence.unavailable` (`UNAVAILABLE`, 503), which
  says that the database cannot be reached. `brix.persistence.owner.failures` counts it so too. An event or command
  handler that calls another owner's contract after its deadline is refused the same way, and its delivery now spends
  an attempt, as any late handler's does; it waited for the database without spending one. A connection asked for in
  time that the pool does not give by the deadline is still `persistence.unavailable`, as is a database that cannot be
  reached, and a delivery still waits for both.
- **Command, query, notification and policy audit failures answer at the status of their category.** Every code of
  `CommandSubmitException`, `BrixQueryException`, `NotificationException` and `PolicyAuditException` declares its
  category, so every code of the API now does, and a test fails a code that does not. `command.access_denied` is
  `DENIED` (403, was 500); `command.provider_missing` is `UNAVAILABLE` (503, was 500);
  `notification.delivery.failed`, a message the mail server refused, failed or timed out, and
  `notification.delivery.unavailable` are `UNAVAILABLE` (503, was 500), like `external_http.failed`. A refusal of the
  plugin's own request (`command.invalid`, `command.undeclared`, `query.invalid_request`,
  `notification.request.invalid` and the like) and `audit.policy_use_write_failed` say `INTERNAL` (500, as before): the
  caller cannot fix them. The query codes answer the statuses they answered before, now from their categories;
  `query.provider_failed` is still `platform.unknown`. A command handler that runs into `command.access_denied` or
  `query.access_denied`, the user it acts for lacking a permission, now rejects its command with that code instead of
  being retried and parked; the other codes are retried as before.
- **Three codes that mix causes answer by the cause.** `query.provider_failed` whose provider's database was out of
  reach, or whose lock was not free in time (reason `transient`), answers 503 with its own code instead of 500
  `platform.unknown`; any other provider failure is still `platform.unknown`. `audit.policy_use_write_failed` and
  `command.outbox_append_failed` answer 503 when the database was out of reach (reason `unavailable`) and 504 when the
  write ran out of time (reason `timeout`), 500 otherwise. The outbox append now records that reason, as the policy
  audit already did. The codes and their categories stay as they are, the envelope still carries the code only, and a
  command handler that runs into any of them is retried as before.
- **A command and a policy audit record answer 503 however the database is out of reach** (root BRX-RS-DATA-042,
  BRX-RS-ERROR-013; standard-link plan queue item 42, D273). When one of the two was the first statement of its
  transaction and the pool had no connection to give, because others held them all or the database refused new ones,
  `command.outbox_append_failed` and `audit.policy_use_write_failed` recorded the reason `failure` and answered 500.
  They now record `unavailable` and answer 503, as the entry above says they do, and
  `brix.tenant.isolation.policy.audit.failures` counts the audit's under that reason. The runtime judges both by the
  rule it judges a repository's failure by, so the three cannot differ again. The other reasons and the codes stay as
  they are.
- **Payloads keep one format, whatever the host configures for Jackson.** The runtime writes and reads every event
  and command payload with its own payload codec, `MessagePayloads`, instead of the host's `ObjectMapper`: no
  `spring.jackson.*` property, customizer or other mapper changes what the outbox records or what a handler reads.
  The format is the one hosts wrote before, with two changes: a member whose value is null is left out instead of
  written as `null`, and a `BigDecimal` is written in plain notation (`1000`, not `1E+3`). A command's provider now
  reads a `BigDecimal` with its scale and every digit; it read `10.50` as `10.5` before. Command fingerprints do not
  change. `EventSchemaContract` validates a sample payload as the outbox writes it. `EventDelivery`,
  `CommandDelivery`, `InProcessEventTransport`, `CommandMessages`, `MessagePayloads.read` and
  `OwnerPersistenceUnits` no longer take an `ObjectMapper`. See
  [The payload on the wire](../guides/events-and-commands.md#the-payload-on-the-wire).
- **The Kafka transport carries a payload as it was committed.** Its envelope carries the payload as
  `MessagePayloads` writes it, and its subscribers and the replay of a parked event read it back the same way. A
  decimal arrives with its scale and every digit: `10.50` stays `10.50` and `12345678901234567890.1234567890` keeps
  its thirty digits, where both were read as a `double` on the way before (`10.5`, `1.2345678901234567E19`). A
  command's provider therefore takes its key with the same fingerprint over Kafka as in process. The direct bus of
  BEST_EFFORT events, `KafkaEventBusCapability`, writes its payloads with `MessagePayloads` too: a member without a
  value is left out there as well (a legacy event's empty `correlationId`, `causationId` and `traceId` included), a
  `BigDecimal` is written in plain notation and a `Duration` as `"PT1M30S"` instead of `90.000000000`. The envelope's
  own fields do not change. A record that was on a topic or parked before carries the value it was sent with.
- **A refused event answers with its own code.** `EventPublishException` is now a `BrixException` with a stable code
  of `EventPublishException.Code`, each with its category: `event.invalid`, `event.undeclared`,
  `event.no_active_transaction`, `event.tenant_unreached` and `event.payload_invalid` are the publishing plugin's
  defect (`INTERNAL`) and answer 500 with the code, where every refused publish answered 500 `platform.unknown`
  before. The exception carries the code, the event type as `eventType` and the cause; its message is the code.
  The bus logs why in one WARN line, `event=event.publish_refused`, with the code, the owner, the event type, the event
  id and a reason token, never a value of the event. On the direct bus `KafkaEventBusCapability`, an event without a
  tenant raises `event.invalid` instead of an `IllegalArgumentException`, a payload that does not write
  `event.payload_invalid` instead of `EventSerializationException`, and a record Kafka can never take `event.invalid`.
  A command or event handler that runs into one is retried and then parked as before; a task's attempt, a platform
  operation's audit record and a policy event's delivery record now carry the code instead of a generic failure.
- **A published event's payload is checked against its schema.** The runtime validates every payload, as it writes it,
  against the JSON Schema the publisher's manifest declares for the event type: a CRITICAL or STANDARD event before it
  is written to the outbox, a BEST_EFFORT event before it is handed to its sender. It asserts `format` (a `date-time`
  with its offset, a `date` that exists) and the integer ranges (`int32`; `int64`, or no `format`), and treats
  `x-brix-*` keywords as annotations. A payload that breaks its schema is refused with `event.payload_invalid` (500),
  and the exception rolls the unit of work back, business change included. The WARN line names each violation by its
  path and rule, never by a value; a member name the schema does not declare, such as a map's key, is written `*`.
  Before, nothing checked a payload at runtime, and a subscriber met it first.
- **Every published event declares a schema that compiles.** A plugin whose publication has no `schemaRef`, or whose
  schema does not compile under these rules (another dialect than 2020-12, a `pattern` that is no regular
  expression, a `$ref` to a schema that is not a brix schema on the class path), no longer starts; before, a
  publication without a `schemaRef` was skipped.
- **`EventSchemaContract` checks what a host checks.** The build-time contract of the `runtime-orchestrator` test
  jar validates a sample payload under the same rules, so a `LocalDateTime` in a `date-time` property or an `int32`
  out of range now fails the build, and it takes a `Duration` or a `Period` as the string it is written as, where it
  expected an object.
- **A map's empty `Optional` is left out of a payload,** as a record's is; it was written as `null`.
- **An event's or a command's payload takes at most 256 KiB.** The runtime measures every payload, as it writes it and
  as the transports carry it, with every number in plain notation, before it checks its schema, and refuses one over
  262,144 UTF-8 bytes in the publish or submit call: `event.payload_too_large` and `command.payload_too_large`, both
  the sender's defect (`INTERNAL`, 500). The exception carries the event or command type, the payload's `size` and the
  `limit`; the event buses log one WARN line, `event=event.publish_refused` with `reason=payload_too_large`, the size
  and the limit. The limit is the same for every reliability, on the owners' buses, the host's direct bus and both
  transports, and no setting changes it. A `double` that Java writes with an exponent counts with all its digits, as
  Kafka carries it (`1.0E300` takes 301 bytes). A payload the runtime writes but cannot read back, such as a number of
  more than 1,000 digits, is refused too: an event with `event.payload_invalid` (`payload_unreadable`; the owner's bus
  let a `JacksonException` out, the direct bus answered `event.invalid`), a command with `command.invalid` (it was
  taken and then parked by its provider). Keep large contents in `FileStorageCapability` and carry their path. Before,
  nothing limited a payload, and an event larger than Kafka takes (1 MiB by default) was parked when the relay sent it.
- **The password policy reads its breached-password list through its own class.** platform-identity's
  `PasswordPolicy` opens `META-INF/brix/identity/breached-passwords.txt` with `PasswordPolicy.class.getResourceAsStream`
  instead of through its class loader, because plugin code holds no class loader (root BRX-RS A-2). For a class on the
  class path this finds the same resource, so the policy accepts and refuses the same passwords. New tests check every
  password on the list and that the list is found whatever the thread's context class loader is.
- **The tenant and identity owners' entities write no column types of their own.** Their JSON documents
  (`Tenant`'s five, `BizUserProfile`'s `preferences` and `extended`, `TenantAuditLog.context`) drop
  `columnDefinition = "JSONB"` and keep `@JdbcTypeCode(SqlTypes.JSON)`, which the dialect maps to each database's
  JSON type (root BRX-RS-DATA-024 item 2). Their long texts (`Organization.description`,
  `TenantAuditLog.description`, `PlatformAdmin.notes`) replace `columnDefinition = "TEXT"` with
  `length = Integer.MAX_VALUE`. On PostgreSQL Hibernate still derives `jsonb` and `text`, the types the migrations
  create, and binds the values as before, so no migration is added; another database gets its own types (H2: `json`
  and `clob`) instead of PostgreSQL's spelled out.
- **brix's plugin and operational modules check exactly their own classes.** The `ArchitectureTest` of the
  platform's plugin modules (platform-audit-api, platform-audit-core, platform-audit-server, platform-auth,
  platform-auth-api, platform-identity, platform-tenant, platform-tenant-api), of its operational modules
  (platform-admin, platform-auth-operational) and of the samples' core and server modules reads the module's classes
  with `ModuleClasses` instead of naming packages, as the samples' api modules and a generated plugin already did.
  platform-auth's test no longer also checks the classes of platform-auth-api, platform-auth-operational and
  platform-auth-servlet, nor platform-tenant's those of platform-tenant-api, which share their package names: each of
  those runs its own test. The guides' examples read classes the same way.
- **The platform's identity, tenant and audit owners register no entities themselves** (root BRX-RS-DATA-025,
  DATA-027). `PlatformIdentityAutoConfiguration`, `TenantAutoConfiguration` and `PlatformAuditAutoConfiguration` no
  longer declare `@EntityScan`: each manifest declares `PersistenceCapability`, and the persistence adapter registers
  the owner's entities from the manifest's artifact and the artifacts it lists under `modules`, as it does for every
  plugin. The host registers the same three entity packages as before.
- **A command client checks its request type's schema** (root A-22). `CommandCapability.client(type)` refuses with
  `command.invalid` a request type that does not carry the contract's `@ContractSchema`: exactly the request schema the
  owner declares when the owner runs on the host, otherwise a schema of the type's version, as query clients already
  check theirs. A plugin takes its clients when it starts, so a wrong type stops its start. The generated types from
  the owner's `-api` artifact pass; the runtime's descriptor of a provided command keeps its request schema
  (`ProvidedCommand.requestSchemaRef`).
- **A command owner's handler takes the declared request type** (root A-22). When a plugin starts, the payload type
  of each of its command handlers must carry the `@ContractSchema` of the `request.schemaRef` it declares, as a query
  handler's types already must; a type of another schema, or of none, stops the plugin. The type generated into the
  owner's own `-api` artifact passes.
- **The contract generator marks the constants classes it writes** with `@GeneratedContractConstants`, which the
  plugin profile's `noHandMadeQueryOrCommandTypes` looks for. An api module with query or command contracts fails its
  `ContractSourcesTest` until it regenerates them: run the test with `-Dbrix.contracts.write=true`, review that only
  the import and the annotation were added, and commit. The records and `contracts.api` do not change.
- **The dispatcher checks the caller before the request** (root 3.4.0 BRX-RS-MANIFEST-022, RFC-010). The
  authentication, tenant context and permission checks now come before the request is built and checked against its
  schema. A call without a verified caller gets 401 `endpoint.authentication_required` and a caller the entry refuses
  403, whatever the request, and neither is told what the request breaks: before, a request that broke its schema got
  400 `endpoint.invalid_request` and its violations first. A call that passes the checks, and a call to an anonymous
  entry, is answered as before. Plugins change nothing. See [Failures](../guides/endpoints.md#failures).
- **The dispatcher's access refusals have lowercase codes** (root BRX-RS-ERROR-012; standard-link plan queue item 39,
  D264). Each keeps its status; a client that compares the code changes it:

  | Before | Now | Status |
  |---|---|---|
  | `ENDPOINT_AUTHENTICATION_REQUIRED` | `endpoint.authentication_required` | 401 |
  | `ENDPOINT_TOKEN_NOT_ACCEPTED` | `endpoint.token_not_accepted` | 403 |
  | `ENDPOINT_TENANT_CONTEXT_FORBIDDEN` | `endpoint.tenant_context_forbidden` | 403 |
  | `ENDPOINT_TENANT_CONTEXT_REQUIRED` | `endpoint.tenant_context_required` | 403 |
  | `ENDPOINT_PERMISSION_DENIED` | `endpoint.permission_denied` | 403 |

  `EndpointAccessDeniedException` (runtime-orchestrator) holds the new codes and no longer extends
  `EndpointHandlingException`. The idempotency refusals `endpoint.idempotency_key_required`,
  `endpoint.idempotency_in_progress` and `endpoint.idempotency_conflict` keep their codes and their 400, 409 and 422;
  they are now `EndpointIdempotencyRefusedException`, a `BrixException` whose codes declare `INVALID`, `ABORTED` and
  `CONFLICT`. One that a write through an internal contract raises comes out through the handler, and the handler's
  plugin reads its code from `errorCode()`.
- **The tenant owner's failures name their module and declare a category** (root BRX-RS-ERROR-007, ERROR-012,
  ERROR-018; multi-tenant BRX-TENANT-CONTRACT-006; standard-link plan queue item 39, D263, D267).
  `TenantAdministrationException` (platform-tenant) is a `BrixException`, and its codes are `platform-tenant.` and the
  old code in lowercase. platform-admin's FIRST_OWNER invitation endpoints and platform-tenant's FIRST_OWNER acceptance
  no longer choose the status: the runtime answers with the code's category, which gives each code the status it had,
  and the answer's message is the code. A client that compares the code changes it:

  | Before | Now | Status |
  |---|---|---|
  | `TENANT_NOT_FOUND` | `platform-tenant.tenant_not_found` | 404 |
  | `FIRST_OWNER_IDENTITY_NOT_FOUND` | `platform-tenant.first_owner_identity_not_found` | 404 |
  | `FIRST_OWNER_INVITATION_INVALID` | `platform-tenant.first_owner_invitation_invalid` | 404 |
  | `FIRST_OWNER_INVITATION_MISSING` | `platform-tenant.first_owner_invitation_missing` | 404 |
  | `FIRST_OWNER_INVITATION_EXISTS` | `platform-tenant.first_owner_invitation_exists` | 409 |
  | `TENANT_NOT_PENDING_ACTIVATION` | `platform-tenant.tenant_not_pending_activation` | 409 |
  | `FIRST_OWNER_INVITATION_NOT_REVOKABLE` | `platform-tenant.first_owner_invitation_not_revokable` | 409 |
  | `FIRST_OWNER_INVITATION_NOT_ACCEPTABLE` | `platform-tenant.first_owner_invitation_not_acceptable` | 409 |
  | `FIRST_OWNER_INVITATION_EMAIL_MISMATCH` | `platform-tenant.first_owner_invitation_email_mismatch` | 409 |
  | `FIRST_OWNER_INVITEE_IDENTITY_NOT_ELIGIBLE` | `platform-tenant.first_owner_invitee_identity_not_eligible` | 409 |
  | `FIRST_OWNER_INVITEE_IDENTITY_NOT_ACTIVE` | `platform-tenant.first_owner_invitee_identity_not_active` | 409 |
  | `FIRST_OWNER_ALREADY_EXISTS` | `platform-tenant.first_owner_already_exists` | 409 |
  | `NOTIFICATION_PROVIDER_MISSING` | `platform-tenant.notification_provider_missing` | 503 |
  | `FIRST_OWNER_INVITE_BASE_URL_NOT_CONFIGURED` | `platform-tenant.first_owner_invite_base_url_not_configured` | 503 |
  | `FIRST_OWNER_INVITE_BASE_URL_INVALID` | `platform-tenant.first_owner_invite_base_url_invalid` | 503 |
  | `FIRST_OWNER_SETUP_BASE_URL_NOT_CONFIGURED` | `platform-tenant.first_owner_setup_base_url_not_configured` | 503 |
  | `FIRST_OWNER_SETUP_BASE_URL_INVALID` | `platform-tenant.first_owner_setup_base_url_invalid` | 503 |
  | `TENANT_EVENT_SERIALIZATION_FAILED` | `platform-tenant.tenant_event_serialization_failed` | 500, was 400 |
  | `FIRST_OWNER_ACTOR_IDENTITY_REQUIRED` | `platform-tenant.first_owner_actor_identity_required` | 403 |
  | `platform.unknown` | `platform-tenant.tenant_code_exists` | 409, was 500 |
  | `platform.unknown` | `platform-tenant.installation_quota_exceeded` | 409, was 500 |

  `FIRST_OWNER_ACTOR_IDENTITY_REQUIRED` is the acceptance's own: a token that is neither an actor's access token nor an
  identity token allowed to accept. The last two were no refusal at all but an unexpected exception: a tenant code
  another tenant has, at the tenant's creation, and a FIRST_OWNER acceptance when the installation has no tenant slot
  left, which the hosted acceptance page now tells apart as the tenant limit, where it said the service was unavailable.
  What the runtime refuses before the acceptance and the tenant session, a call without a verified caller, a
  tenant context the entry forbids or lacks, a role without the permission, and a request its schema refuses, it
  answers with its `endpoint.*` codes, as it already did; the handlers' own codes for these, `FIRST_OWNER_AUTH_REQUIRED`,
  `FIRST_OWNER_AUTH_INVALID`, `FIRST_OWNER_TENANT_CONTEXT_FORBIDDEN`, `FIRST_OWNER_REQUEST_REQUIRED`,
  `FIRST_OWNER_REQUEST_INVALID`, `TENANT_ADMINISTRATION_UNAVAILABLE`, `TENANT_CONTEXT_REQUIRED` and
  `TENANT_ACTOR_REQUIRED`, which no call reached, are gone. A fan-out of pending invitations after an invitee's setup
  that the tenant owner refuses is recorded with the tenant's code, where it said `policy.handler_failed`, and the
  platform audit records a refused platform operation under the new code: `platform-tenant.tenant_not_found` where it
  wrote `tenant_not_found`. The internal contract `TenantAdministration` names the codes since 2.0.0, the last two
  since 2.1.0; it is 3.0.0 now (point 45x-14, in the Removed section).
- **platform-admin's own failures name their module and declare a category** (root BRX-RS-MANIFEST-021, ERROR-012,
  ERROR-018, ERROR-019; standard-link plan queue item 39, D263). The console's audit query and the audit of
  platform-admin's own writes no longer choose the status: the runtime answers with the code's category, which gives
  each code the status it had, and the answer's message is the code. A client that compares the code changes it:

  | Before | Now | Status |
  |---|---|---|
  | `PLATFORM_AUDIT_QUERY_INVALID` | `platform-admin.audit_query_invalid` | 400 |
  | `PLATFORM_AUDIT_WRITE_FAILED` | `platform-admin.audit_write_failed` | 503 |

  The bootstrap session and the first administrator's creation answer the bootstrap owner's codes, in the next entry.

  What the runtime refuses before these handlers, a call without a verified caller or with a tenant context, it answers
  with its `endpoint.*` codes, as it already did; the handlers' own codes for these, `PLATFORM_AUTH_REQUIRED`,
  `PLATFORM_AUTH_INVALID`, `PLATFORM_TENANT_CONTEXT_FORBIDDEN`, `PLATFORM_BOOTSTRAP_TENANT_CONTEXT_FORBIDDEN` and
  `PLATFORM_BOOTSTRAP_SESSION_REQUIRED`, which no call reached, are gone.
- **The bootstrap owner's refusals name their module and declare a category** (root BRX-RS-ERROR-007, ERROR-012,
  ERROR-018, ERROR-019; standard-link plan queue item 39, D263, D269). `PlatformBootstrapAdministrationException`
  (platform-identity) is a `BrixException`, and the bootstrap session and the first administrator's creation pass it
  on as the owner raised it: the runtime answers with the code's category, where platform-admin answered 400 for any
  `IllegalArgumentException` of the owner and 409 for any `IllegalStateException`, whether the caller or the
  installation's configuration was wrong. A client that compares the code or the status changes it:

  | Before | Now | Status |
  |---|---|---|
  | `PLATFORM_BOOTSTRAP_INVALID_REQUEST` | `platform-identity.bootstrap_setup_code_invalid` | 400 |
  | `PLATFORM_BOOTSTRAP_INVALID_REQUEST` | `platform-identity.bootstrap_session_invalid` | 400 |
  | `PLATFORM_BOOTSTRAP_INVALID_REQUEST` | `platform-identity.bootstrap_email_registered` | 409, was 400 |
  | `PLATFORM_BOOTSTRAP_NOT_READY` | `platform-identity.bootstrap_closed` | 409 |
  | `PLATFORM_BOOTSTRAP_NOT_READY` | `platform-identity.bootstrap_disabled` | 409 |
  | `PLATFORM_BOOTSTRAP_NOT_READY` | `platform-identity.notification_provider_missing` | 503, was 409 |
  | `PLATFORM_BOOTSTRAP_NOT_READY` | `platform-identity.setup_base_url_not_configured` | 503, was 409 |
  | `PLATFORM_BOOTSTRAP_NOT_READY` | `platform-identity.jwt_issuer_missing` | 503, was 409 |

  A wrong setup code, a missing one and any code when the installation configured none are answered alike. A verified
  session whose bootstrap state is missing, which only a broken installation has, is 500 `platform.unknown`, where it
  was 409.
- **The FIRST_OWNER invitation read checks its request and its answer** (root BRX-RS-MANIFEST-022, ERROR-018;
  standard-link plan queue item 39, D270).
  `GET /api/platform/tenants/{tenantId}/first-owner-invitations/current` is typed, as the invitation's creation,
  resend and revoke are. The runtime checks the path's tenant against
  `platform-admin/current-first-owner-invitation-request/1.0.0` before the handler, so a tenant id that is no positive
  integer is answered 400 `endpoint.invalid_request`, where it was 500 `platform.unknown`, and so is a query parameter,
  which the endpoint ignored. Its answer is `platform-admin/current-first-owner-invitation/1.0.0`: the invitation, or
  `null` as `application/json` when the tenant has none, where it was 200 with no body and no content type, which the
  invitation's schema did not allow. A tenant that does not exist is still 404 `platform-tenant.tenant_not_found`. The
  platform console reads `null` as no invitation and changes nothing.
- **The tenant and platform administrator lists check their queries and their answers** (root BRX-RS-MANIFEST-018,
  BRX-RS-MANIFEST-022; standard-link plan queue item 39, D271).
  `GET /api/platform/tenants` and `GET /api/platform/admins` are typed. The runtime checks the query against
  `platform-admin/platform-tenant-list-request/1.0.0` and `platform-admin/platform-admin-list-request/1.0.0` before the
  handler: `page` is an integer from 0, `size` one from 1, `sort` a field the list sorts by, alone or with `asc` or
  `desc` (`ASC`, `DESC`), `status` one of the list's statuses and `q` at most 256 characters, and nothing else may come
  with them. A page or size that is no integer and a status the owner does not know are answered 400
  `endpoint.invalid_request`, where they were 500 `platform.unknown`, and so are a page below 0, a size below 1, a
  sort field or direction the list does not know, an empty or repeated parameter, a longer search and any other
  parameter, which the lists took as page 0, size 1, `createdAt` descending, left out, the first, nothing found and
  ignored. A size above 200 is still answered as 200 and a blank search still filters nothing. The answers are checked
  against `platform-admin/platform-tenant-page/1.0.0` and `platform-admin/platform-admin-page/1.0.0`, which the lists
  named and which did not exist; a row is `platform-admin/platform-tenant/1.0.0`, as a created tenant is, or
  `platform-admin/platform-admin/1.0.0`. The platform console sends only values the schemas allow and changes nothing.
- **An endpoint's body is read after the access checks, and only as JSON** (root 3.4.0 BRX-RS-MANIFEST-022). The
  runtime's controller no longer has Spring read the body before the dispatcher; the dispatcher reads it once the call
  has passed its checks, in `application/json` or `application/*+json`, with every decimal digit. A body of another
  content type is answered 415 as before; so is `application/yaml` now, which a host with Jackson's YAML module used to
  read, numbers as doubles. `EndpointJsonBodyAdvice` is gone.
- **The body of a request has a limit, 1 MiB unless the host sets another** (standard-link plan §11.1, hardening item 6,
  D280). The host used to read a body whole, however long it was, so a single caller could use up its memory, and need
  not have signed in. Now whatever reads a longer body as a stream gets no further than the limit, and the call is
  answered 413: an endpoint's with `endpoint.request_too_large`, once the call has passed its access checks, and that of
  a Spring controller, such as those of the login pages, through the platform's `GlobalExceptionHandler`, with the new
  code `PLATFORM-V-002`. Set `brix.runtime-shell.max-request-body-size` if your host's clients send more. Forms sent
  with `POST` and multipart bodies keep the servlet container's limits, and the management port has none. See
  [Host settings](../guides/endpoints.md#host-settings-and-meters).
  - A body that a Spring controller cannot read because it is not the JSON it should be is answered 400; it was 500, with
    a stack trace in the log.
  - A controller that refuses a request with a `ResponseStatusException` of 413, such as for a file that is too large,
    is answered with `PLATFORM-V-002`; it was `PLATFORM-V-001`.
- **The host waits for the body of a request 30 s in all, unless it sets another time** (standard-link plan §11.1,
  point 2a, D281). A caller that sent its body a byte at a time, or announced one and sent nothing, kept one of the
  host's request threads as long as it liked: Tomcat waited for the next bytes as long as for a new request, 60 s by
  default, and after the answer read and dropped up to 2 MiB of the rest however slowly it came, also for a call it had
  refused before reading the body, such as one without a valid token. Now only the time the reads of a body wait
  counts, and once it reaches `brix.runtime-shell.request-body-timeout` the next read fails: an endpoint's call is
  answered 408 with `endpoint.request_timeout`, once it has passed its access checks, and a Spring controller's 408
  with the new code `PLATFORM-V-003`. Tomcat waits for the next bytes no longer than that and answers 408 itself when
  they do not come. After the call the host reads and drops the rest of the body only while that time lasts, up to
  `server.tomcat.max-swallow-size`; Tomcat's own `maxSwallowSize` is set to 0, so it reads once more at most and closes
  the connection. The management port is not limited, and many slow callers still keep many threads: have the proxy in
  front of the host receive the whole body first, see [A Slow Caller](../guides/deployment.md#a-slow-caller).
  - A controller that refuses a request with a `ResponseStatusException` of 408 is answered with `PLATFORM-V-003`; it
    was `PLATFORM-V-001`.
  - A body sent in chunks may carry no chunk extensions and no trailer fields, which Tomcat keeps only for a host that
    allows them by name anyway: its `maxExtensionSize` is set to 0 and its `maxTrailerSize` to 2, and such a body is
    answered 400. Tomcat reads the size line of a chunk within one read, waiting for each of its bytes, and a line that
    went on kept the read past the host's time as long as the caller liked; one read now waits for 15 bytes at most.
- **The host waits for forms sent with `POST` and multipart bodies no longer either** (standard-link plan §11.1, point
  2b, D282). Tomcat reads them itself as soon as anything asks for a parameter or a part, as Spring's
  `DispatcherServlet` does for every multipart body before it looks for a controller and so before any access check.
  Those reads did not count against the time, so a caller who need not have signed in still kept a request thread as
  long as it liked with such a body sent a byte at a time. Now the waits of every read of a body count, Tomcat's own
  included, and once they reach `brix.runtime-shell.request-body-timeout` the next read fails as when Tomcat's own wait
  for the next bytes ends: Tomcat answers a multipart body 408 itself, through the host's error page, when it read it
  for the parts, as Spring does, and 400 when it read it for a parameter, and closes the connection of a form without an
  answer. A controller that then asks for the parts or the parameters fails with the same end of the wait, which the
  platform's `GlobalExceptionHandler` logs as a warning, no longer as an error with its stack, also when Tomcat's own
  wait for the next bytes ended first. The host logs `event=request.body_timeout` once for each request whose body it
  stopped waiting for on the request's own thread, these included; a call that went on asynchronously and reads its
  body late gets only the handler's warning. A large upload over a slow link has to come within that time as well,
  unless the proxy in front of the host receives it whole first, or the host sets the time longer.
  - The answer to a call that did not read all of its body ends once the host has dropped the rest, and the connection
    is closed after it.
  - An endpoint's call that names no `Content-Type` and whose body cannot be read, as when Tomcat refuses its chunks
    or the caller goes away before sending it, no longer runs its handler as if it had no body. Tomcat answers such a
    call 400 itself, through the host's error page, as it answered it before.
- **A notification sent in a unit of work goes out at its commit** (root 3.4.0 BRX-RS-ERROR-017, RFC-012).
  `NotificationCapability.send` still checks the request and renders the template at once, but inside a unit of work
  it now hands the email to the mail server at the last moment before that unit of work commits: after all of its
  writes, the owner's pending changes flushed to the database first, and after the answer, inbox and outbox records
  the runtime writes for the owner. Emails go out in the order they were sent; the first the server refuses, fails or
  times out stops the rest and rolls the unit of work back with `notification.delivery.failed`, as before. A unit of
  work that rolls back for another reason sends nothing: before, a write after the send that failed left the email
  sent, with a link that could only fail. Outside a unit of work an email goes out at once. Returning from `send`
  therefore no longer means the email went out. An owner called by another owner sends its emails when its own unit
  of work commits, before its caller's. An event or command handler's unit of work now commits inside its call, so an
  email sent at that commit still ends at the delivery's deadline. Plugins change nothing. See
  [Notifications](../guides/backend-development.md#notifications).
- **An event or command delivery runs with its trace on the thread** (root 3.4.0 BRX-RS-ERROR-013, ERROR-017 item 7).
  While the runtime delivers an event or a command, from the inbox record through the handler to the commit and the
  emails sent at it, the logging context holds the delivery's `traceparent` and `traceId`, as it does during an
  endpoint call, and the thread gets its own values back afterwards. An email refused at the commit is now logged with
  the delivery's trace id instead of `-`, and the events, commands and external calls a handler makes continue the
  delivery's trace instead of starting new ones. A message without a well-formed W3C `traceparent` starts a new
  trace, as one without any did. Plugins change nothing. See
  [Events and Commands](../guides/events-and-commands.md).
- **Handlers are bound through factories.** Plugins bind endpoint, query, command, event and task handlers with
  `bindEndpointHandlerFactory`, `bindEventHandlerFactory` and the like. The runtime creates them after the plugin
  started, with the capabilities the manifest requires.
- **Subscriptions start when they are first registered.** A new or renamed subscription does not receive older
  events.
- **The manifest is checked at startup.** Unknown retry, timeout and concurrency policies, a missing schema file, an
  event type with two publishers and an unbound handler all stop the plugin at startup.
- **Every host checks the manifest against its JSON Schema** (root BRX-RS-MANIFEST-001, BOOT-001; standard-link
  plan D152, D153). The runtime reads `META-INF/brix/plugin-manifest.yaml` against `plugin-manifest.schema.json`, the
  file in `packages/@brix/platform-devtools/schemas`, before anything else uses it, and the error names each field.
  - Until now only a web host's plugin registry checked the schema. The runtime's own loader, which the plugin
    runtime, the JPA adapter, the outbox and the migrations use, took a field of one declaration on any other and
    ignored it.
  - These now stop the plugin in every host: `handlerId` or a scope policy on a sent command, `versionRange` on a
    provided command, `retryPolicyRef` or `idempotencyPolicyRef` on a provided query, and earlier names (`routes`;
    an endpoint's `id`, `handler` or `accessPolicy`; an event's `id` or `schema`). So do `internalContracts.requires`
    and a missing section: every section the schema requires is there, even empty.
  - The manifests of this repository's plugins and the create-brix template already pass.
- **`QueryHandler.handle` takes a `QueryInvocation` and returns a `CompletionStage`** (root BRX-RS-MANIFEST-025): the
  request, the caller, the tenant scope, the access decision, the trace and the deadline. A host whose plugins provide
  or call queries must set `brix.query.max-deadline`.
- **Command declarations name their policies** (root BRX-RS-MANIFEST-025). A provided command names its scope,
  access, timeout, concurrency, retry and idempotency policies, by names of their own: `command-envelope`,
  `declared-consumers` or `on-behalf-of:<permission>`, `command-standard`, `partition-serial`,
  `command-transient-retry` and `command-key`. An event policy name on a command, such as `event-standard`, stops the
  plugin at startup. A consumed command names `required` and `versionRange`, and no policies, which the runtime
  refuses there because the provider's apply. A sender declares `CommandCapability` and `data.outbox`, a provider
  `data.inbox`. Unknown names stop the plugin at startup. `CommandInvocation` carries the access decision and the
  business key.
- **An endpoint failure the handler does not map answers `platform.unknown`** with
  `{"errorCode", "message", "traceId"}`; the cause stays in the log.
- **Routes are compared after normalizing** (root BRX-RS-MANIFEST-023). Routes of one method that differ only in
  variable names, slashes, letter case or percent-encoding stop the host. Where two routes match a request, the one
  with a literal segment where the other has a variable answers; before, such a request answered 404. Path variables
  arrive decoded. A plugin route under `/api/platform/**`, or any route under `/oauth2/**`, `/.well-known/**`,
  `/auth/**` or `/bff/**`, stops the host.
- **Handlers no longer see `Authorization`, `Proxy-Authorization`, `traceparent`, `tracestate`, `baggage` or
  `x-trace-id`.** `EndpointInvocation.trace()` is the runtime's trace, never the caller's `x-trace-id`.
- **The first platform administrator is created for a session the runtime verified** (super-admin 4.0.1 §6,
  BRX-SA-BOOT-004). `POST /api/platform/bootstrap/create-first-admin` declares `authentication.mode: required` with
  `policyRef: bootstrap-setup`.
  - The host verifies the BOOTSTRAP_SETUP token before the handler: signature, issuer, audience, expiry, type, role,
    scope and `jti`. The session is the caller, named by its `jti`; no identity stands behind it, so the token-version
    check does not apply to it.
  - The handler gets the session as `caller().principalId()` and never the token. The identity owner checks that it is the session
    it opened last, unused and unexpired, and spends it in the same transaction.
  - A call without a session, or with an expired one, answers 401 `endpoint.authentication_required` before the
    handler, where it answered 400 `PLATFORM_BOOTSTRAP_INVALID_REQUEST`.
  - `bootstrap-setup` accepts the bootstrap session only, for an operational module's entries under
    `/api/platform/bootstrap/`. Every other token policy refuses the session, including an endpoint that names none.
  - In the internal contract `PlatformBootstrapAdministration`, `CreateFirstPlatformAdminCommand` names the verified
    session (`bootstrapSessionId`) instead of carrying its token.
- **Endpoint idempotency `optional` stops the plugin, and `required` has rules** (root BRX-RS-MANIFEST-018). `required`
  needs a typed write endpoint of an authenticated caller, with its schemas, in a plugin with persistence. An
  operational endpoint also names its write contract, and its owner declares `replayableWrites`. The runtime never
  acted on the `required` some platform-admin endpoints declared.
  `POST /api/platform/tenants`,
  `POST /api/platform/tenants/{tenantId}/first-owner-invitations`, its `/resend` and
  `DELETE /api/platform/tenants/{tenantId}/first-owner-invitations/{invitationId}` are typed and replay their answers:
  a caller must send an `Idempotency-Key`, and the platform console does. So does
  `POST /api/platform/bootstrap/create-first-admin`, under the bootstrap session: a retry needs the same session and
  key, which the console keeps, and gets the first answer; a spent session writes nothing more under another key, and
  an expired one gets 401 instead of the answer. A request its schema refuses answers 400 `endpoint.invalid_request`. The revoke answers 204 with no body, where it
  answered 200 with an empty one, and takes no query parameters; a retry under its key hears 204 again, not that the
  invitation is no longer revokable. platform-tenant's FIRST_OWNER acceptance replays its answer, under the hash of the invitation token.
- **`ManagedTask.execute(TaskInvocation)`** (root BRX-RS-MANIFEST-027). The run receives its trigger, deadline,
  cancellation and attempt. It is the one method of `ManagedTask`: `run()` is gone (see Removed).
  `tasks.provides[].transaction` (`required`, `read-only`, `none`) picks the unit of work.
- **Enums are open** (root BRX-RS-CAP-021). A minor version may add enum values at the end. When a command or event
  arrives with a value the receiver's type does not know, the runtime reads it as null: an optional property is
  empty, and a payload that requires it is invalid. A type list `["<type>", "null"]` is accepted for an optional
  property.
- **A command's business key is unique per sender and tenant.** Two senders, or two tenants, using the same key no
  longer meet at the owner.
- **Connections are taken lazily.** A unit of work takes a pooled connection only for its first statement, and a
  query's provider waits for one no longer than the query's deadline. The host warns at startup when its pool is
  smaller than the work that holds connections. `brix.persistence.lazy-connections: false` turns it off.
- **The installation quota entry checks `platform:tenant:read`** (super-admin BRX-SA-AUTH-006).
  `GET /api/platform/license/quota` used `platform:license:read`, which is not in the super-admin permission
  catalog; the quota is the tenant owner's data, and the tenant list already shows it on each row under
  `platform:tenant:read`. The platform console's License / quota page, its menu entry and its dashboard card follow,
  and `PLATFORM_ADMIN_PERMISSIONS.LICENSE_READ` is gone from `@brix-sdk/platform-admin-web`. A super
  administrator's token carries both codes today, so nothing changes for one.
- **A platform super administrator's token carries the permission catalog and nothing else** (super-admin
  BRX-SA-AUTH-006). The token and the login response list the ten IDs of `PermissionCode`; the seven codes outside
  it (`platform:tenant:manage`, `platform:tenant:view`, `platform:admin:manage`, `platform:audit:view`,
  `platform:system:config`, `platform:license:read`, `platform:data:recovery`) are gone. No entry and no console page
  checked them. A token issued before keeps them until it expires.
- **The platform permission seed is the catalog** (super-admin §3.3). The forward migration platform-auth `V5` deletes
  the ten codes outside `PermissionCode` from `auth_permission`, their grants, and the `BOOTSTRAP` role with its
  grants and any user's link to it: Bootstrap is a setup session, never a database role. `V1` to `V4` are unchanged.
  Nothing reads these tables, so no behaviour changes; the tenant roles `TENANT_ADMIN` and `USER` stay.

### 🗑️ Deprecated

- In TypeScript, for removal in 4.0.0: `AuthCapability.hasRole`, `hasAnyRole` and `hasAllRoles` (web; `hasRole` on
  mobile), and `useAuth()`'s `hasRole` and `hasAnyRole`. Use `hasPermission`, `hasAnyPermission` and `hasAllPermissions`.
- `EndpointHandlingException`, for removal in 4.0.0: with it the handler chose the HTTP status, which the runtime
  decides (root BRX-RS-MANIFEST-022). Throw a `BrixException` whose code declares its category; the runtime answers
  with the category's status (see [Failures](../guides/endpoints.md#failures)). Until 4.0.0 the runtime answers it with
  the status it carries. Brix's own main code no longer throws it; the guard module's
  `EndpointHandlingExceptionUsersTest` fails the build when another main source of the repository names it.
- `NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_PASSWORD_RESET` and its template `platform.admin.setup.password-reset`,
  for removal in 4.0.0: a platform administrator has no password, and Brix does not send it. Whom another administrator
  resets gets `PLATFORM_ADMIN_SETUP_ADMINISTRATOR`.
- `TenantAccessCapability.findPendingFirstOwnerInvitation` and its `FirstOwnerInvitationRecord`, for removal in 4.0.0: use
  `findPendingInvitation`, which finds the invitations of later members, too. Brix does not call the older one.

### 🗑️ Removed

- **The entries `globals` and `ui` of `@brix-sdk/shared-runtime-web`, which nothing used:** `injectGlobals`, `checkGlobalsInjected`,
  `getGlobalReact`, `getGlobalReactDOM` and `clearGlobals`, which put the host's React on `window` for other scripts, and the whole of MUI and
  Emotion under `/ui` and the name `UIRuntime`. The bundler's shared configuration keeps React to one copy. The entries `react`, `router`,
  `state`, `mf-config`, `versions` and `runtime-identity` stay. To do: take components from `useUI()`; a plugin may not use MUI itself.
- **Types that an older login left behind in `@brix-sdk/runtime-sdk-api-web`:** `AuthSessionInstallProvider` and
  `AuthSessionInstallCredentials`, with which a page that completed a login handed its token to the host; `requireMfa`, `mfaSession` and
  `mustChangePassword` of `LoginResult`; and the stage `'mfa-challenge'` of `VerifiedBootstrapContext`. No login of Brix sets them. A browser
  holds no token (root BRX-RS-SECURITY-012): `AuthCapability.login()` leads to the login, whose pages ask for everything it needs, and the BFF
  keeps the session. A host of your own that still hands `@brix-sdk/platform-auth-web` a context with that stage has nobody signed in, as with
  any unknown stage.
- **Login and helper types that nothing used in `@brix-sdk/runtime-sdk-api-web`:** `LoginStep` and `TenantOption` with the members `status`,
  `identityToken` and `tenantOptions` of `LoginResult`; `BaseUser`, `AuthInfo`, `TenantFeature`, `TenantCapabilityConfig`, `CapabilityMetadata`,
  `SimpleCapabilityProvider`, `RouteChangeListener`, `Optional`, `RequiredFields`, `DeepReadonly`, `ApiResponse`, `ApiError`, `PagedResponse`,
  `PagedRequest`, and the older names `RouterCapability`, `RouterCapabilityType` and `NavigationOptions`. `@brix-sdk/runtime-sdk-react` passed on
  `AuthInfo` and does not any more. Whoever belongs to several tenants chooses one on the host's sign-in page. To do: take `NavigationCapability`,
  `NavigationCapabilityType` and `NavigateOptions`.
- **Event types that nothing used in `@brix-sdk/runtime-sdk-api-web`, and the event on a failed HTTP call:** `GovernedEventBusCapability`,
  `EventBusCapabilityConfig`, the queue limits (`Backpressure…`), `BaseEvent` and the other types of events, subscriptions and publishing;
  `SYSTEM_HTTP_ERROR_EVENT` with its payload and `HTTP_ERROR_TOAST_DEDUP_WINDOW_MS`; in `@brix-sdk/infra-adapter-http-web` the option `eventBus`
  and the helpers of `interceptors/error`. No host gave the adapter a bus, and nobody listened. `EventBusCapability`, `useEventBus()` and
  `EventHandler` stay. To do: handle a failed call where it is awaited; it throws `HttpError`, as before.
- **Page state and configuration in `@brix-sdk/runtime-sdk-api-web` and `@brix-sdk/runtime-sdk-react`:** `PluginStateCapability`
  (`StateStoreCapability` in TypeScript), `usePluginState()`, `ConfigStoreCapability` (`ConfigCapabilityType`), `useConfig()` and their types, and
  the getter `state` of `WebUIRuntime`. Nothing implemented them. The Java `StateStoreCapability` stays. To do: keep the state of a page in React
  state, and read settings from the plugin's own endpoint. The lint rules against `localStorage`, `sessionStorage` and Redis clients refuse the
  same as before; their messages now say this.
- **The layout in `@brix-sdk/runtime-sdk-api-web` and `@brix-sdk/runtime-sdk-react`:** `LayoutCapability`, `useLayout()`, `useResponsive()`,
  `LayoutCapabilityConfig`, `LayoutGovernancePolicy` and their types. Nothing implemented them: the host's console lays out its own frame, and
  a page lays out itself with the components of `useUI()`. To do: nothing, a call of these hooks always failed.
- **Loading plugins at run time in `@brix-sdk/runtime-sdk-api-web` and `@brix-sdk/runtime-sdk-react`:** `RemoteLoader`, `PluginLoaderCapability`,
  `usePluginLoader()`, `usePluginLoaderOptional()`, `PluginLoader`, `PluginInstance`, `PluginManifest`, `PluginMetadata`, `PluginDependency`,
  `PluginLoadError`, `PageConfig`, `ModuleMetadata`, `ModuleState`, `ModuleLifecycleEvent` and their types. Nothing implemented them: a host
  builds the plugins' pages in. `PluginEntry`, `PluginLifecycle`, `PluginContext` and `PluginStatus` stay. Nothing to do.
- **Four web packages that nothing used:** `@brix-sdk/platform-shared` (helpers for ids, dates, checks and retries),
  `@brix-sdk/platform-config-web`, `@brix-sdk/platform-router-web` and `@brix-sdk/platform-state-web` (implementations of capabilities
  that no host installs). npm keeps their 1.0.0; no later version follows. Nothing to do.
- **The menus and routes from plugin manifests in `@brix-sdk/platform-navigation-web`:** `ManifestAggregator`, `MenuRegistry`,
  `DynamicMenuProvider` and their types. Only the routes that left `platform-frame-web` used them. `NavigationCapabilityImpl`, `PageRegistry`
  and `GovernancePolicyImpl` stay. A host builds its menu and routes from its own composition.
- **The nine React Native packages:** `@brix-sdk/runtime-sdk-api-mobile`, `@brix-sdk/platform-frame-mobile`, `@brix-sdk/platform-tenant-mobile`
  and `@brix-sdk/infra-adapter-{module,navigation,storage,device,biometric,push}-mobile`. No app used them, and npm has none of them. The plug-in
  form `ui-mobile` stays in the manifest. The lint rule for a Repository's HTTP calls knows the web contract only; the rest of the layer rules still
  holds for a `ui-mobile` package. Nothing to do.
- **The two packages of the old sign-in:** `@brix-sdk/platform-auth-ui-web` (login and register forms, Google buttons,
  `PermissionGate`, `usePermission`) and `@brix-sdk/platform-auth-service-web` (a login that kept its tokens in the browser).
  No page used them, the server no longer has the paths that they called, and npm has neither. Signing in happens on the host's
  sign-in pages, `@brix-sdk/platform-hosted-login-web`. To do in a page: ask `useAuth().hasPermission(code)`, with `useAuth` from `@brix-sdk/runtime-sdk-react`, instead of
  `PermissionGate` and `usePermission`. The lint rule `no-role-authorization` still refuses `hasRole`, `hasAnyRole` and
  `hasAllRoles`; its two checks for `useRole` and `PermissionGate` went with the package.
- **What no console used in `@brix-sdk/platform-frame-web`:** the ready-made pages, `ConsoleLayout`, `PortalLayout`,
  `MinimalLayout`, `AppLayout`, the routes for plugins loaded at run time, `LayoutCapabilityImpl`, `HttpErrorToaster`, `compactPreset`,
  the texts under `/i18n`, and the sub-paths `/pages`, `/layouts`, `/components`, `/hooks` and `/i18n`. `ProtectedLayout`, `AppHeader`,
  `AppSidebar`, the theme and its storage stay, and come from the package's main entry. To do in a host: take `ProtectedLayout` and
  mount the plugins' pages in the host's own routes, as the enterprise console does.
- **Three web packages that nothing used:** `@brix-sdk/brix`, which only passed on what other packages export,
  `@brix-sdk/runtime-manifest-web` (a second manifest format, for plugins loaded at run time) and
  `@brix-sdk/platform-eventbus-web` (an event bus inside one page). npm has none of them. Import hooks from
  `@brix-sdk/runtime-sdk-react` and types from `@brix-sdk/runtime-sdk-api-web`, as the scaffold does. The contract
  `EventBusCapability` and `useEventBus()` stay; a host that needs them gives an implementation of its own.
- **Five web adapters that nothing used:** `@brix-sdk/infra-adapter-mf-web` (Module Federation), `-iframe-web`, `-router-web`
  (React Router), `-state-web` (Zustand) and `-native-web`. No console, sign-in page or scaffold template imported them, and
  npm has none of them. To do in a host that used one from the sources: routes and the plugins' pages come from the host's
  composition; `react-router-dom` and `zustand` come from `@brix-sdk/shared-runtime-web`.
- **`@brix-sdk/infra-adapter-ui-native`.** MUI is the one implementation of the components behind `useUI()`:
  `@brix-sdk/infra-adapter-ui-mui`. To do in a host that gave its pages the native adapter: give them `createMuiUIAdapter`
  and, for its tokens, `MuiDesignTokenResolver`. Pages do not change. Whoever wants another library behind the pages writes
  an adapter for `UIAdapter` and runs the contract tests on it (`packages/@brix/platform-devtools/ui-adapter-contract-tests`).
- **The platform administrators' login with a password** (root S-19 and BRX-RS-SECURITY-001, super-admin
  BRX-SA-AUTH-003). An administrator signs in at `/auth/platform/login` and sets up at `/auth/platform/setup`, both with
  a passkey. Nothing changes for staff, who sign in at their tenant with a password and the code of an authenticator
  app. What other entries say about the platform console's own login, its lock and its setup went with it.
  - To do before the update, in this order:
    1. Set `brix.identity-provider.enabled=true` with its issuer, which needs HTTPS and a domain name (see
       [the deployment guide](../guides/deployment.md#passkeys-belong-to-a-domain)), and run the platform console on its
       session at the BFF. Without them the host starts, but nobody can sign in to its platform console any more.
    2. See that every administrator has a passkey and keeps their recovery codes in a safe place. One without a passkey
       gets a setup link from an operator, see `docs/ops/platform-administrators.md`.
    3. A version without the page `/auth/platform/setup` has nowhere to register a passkey: its administrators get their
       links after the update, and nobody is in the platform console until then. So have ready what a link needs: a mail
       server, `brix.identity.platform-admin-setup.setup-base-url`, an operator's key, and the endpoint `platformsetup`
       on the management port.
  - `POST /api/platform/auth/login`, `POST /api/platform/auth/login/totp`, `GET /api/platform/auth/setup/validate`,
    `POST /api/platform/auth/setup/totp/init` and `POST /api/platform/auth/setup/complete` are gone: they answer 404,
    as any address that nobody serves, and the code `platform-admin.setup_link_invalid` went with them. Of the endpoints
    below `/api`, only `GET /api/platform/bootstrap/status` serves callers whom nobody has verified.
  - The host takes a platform administrator's token only when it comes from a login with a passkey: its `acr` is
    `brix:aal2-phr`, and its `amr` names the key, `hwk` or `swk`. Any other is an invalid token, 401 where a caller must
    sign in. So whoever signed in with a password before the update is signed out; a session of the new login goes on.
    A page of the console that was open before the update keeps its old code, and to somebody who signed in with a
    password it only shows `HTTP 401`: tell the administrators to load it again.
    A host of the version before that still runs beside it signs people in with a password, for itself alone.
  - The platform audit gets no new `IDENTITY_LOCKED`: failed logins lock no administrator any more. Whoever watches for
    it watches `SUPER_ADMIN_LOGIN_FAILED` instead. The records of before stay.
  - A script cannot sign in as an administrator any more: a passkey needs its owner.
  - The version before brings its login back when a host returns to it, with the passwords, the codes and the locks as
    they were left, as long as migration V014 (below) has not run. After V014 it needs a backup of the database from
    before. The pages of that login are in the console's static files, so return with those as well.
  - To do in a host: take the module `platform-auth-operational` out of its dependencies, and its id
    `platform-auth-flow` out of `brix.runtime-shell.required-operational-modules`: a host that still requires it does
    not start. It is gone, and so are the settings `brix.platform.auth.lockout.*`. `brix.platform.mfa.*` stays: its key
    encrypts the second factors of staff, and what the hosted login and the consoles' sessions keep.
  - Access tokens last 15 minutes. A longer `platform.security.jwt.access-token-expiration-seconds` counted for the
    login with a password alone; its default is 900 now, no longer 3600.
  - In the SDK, under exemption EX-2026-024 and without a deprecation, as this SDK has never been released:
    - `AuthFlowCapability`, with `LoginCommand`, `MfaVerifyCommand`, `LoginStatus`, `LoginResult` and
      `AuthFlowException`. The hosted login takes its place, and nothing in the SDK does.
    - `IdentityAccountCapability.decidePlatformLogin`, `completePlatformLogin`, `platformLoginLockedUntil` and
      `PlatformLoginDecision`. A login with a passkey asks `findPlatformPasskey` and `completePlatformPasskeyLogin`, and
      records a refusal with `recordPlatformLoginRefusal`.
    - `JwtIssuerCapability.issuePlatformAdminToken` with `PlatformAdminTokenRequest`: use `issuePlatformAccessToken`,
      which takes the login it is for. `issuePlatformMfaChallengeToken` with `PlatformMfaChallengeTokenRequest`: there
      is no second step any more. `getAccessTokenExpirationSeconds` and `getIdentityTokenExpirationSeconds`: an
      `IssuedToken` says itself until when it holds.
  - In `platform-auth`, the package `io.brix.platform.auth.flow`, `TokenType.MFA_CHALLENGE` and the platform role of
    `AuthenticatedUser`, which nobody read any more.
  - In `@brix-sdk/platform-admin-web`, the pages `/platform/login`, `/platform/login/totp`, `/platform/setup` and
    `/platform/me/password`, with their entries in `PLATFORM_ADMIN_ROUTES` and `PLATFORM_ADMIN_API`, their request and
    response types and the guard policy `setup-only`. The package has never been on npm. The dashboard's card for one's
    password leads to `/platform/me/security` now, one's own passkeys and recovery codes.
  - To do in a host that shows these pages: say where the four addresses lead, as people have them in their bookmarks.
    The enterprise host leads the last to `/platform/me/security` and the others to `/platform`. Admit whoever opens a
    page of the policy `platform-authenticated`, and send whoever is not signed in to the login at the BFF: the pages
    themselves only say that one has to sign in. They no longer lead to `/platform/login`.
  - An endpoint can no longer declare `authentication.mode: setup-token` with `policyRef: platform-setup-token`, which
    only the old setup used: such a module does not start. One that takes a one-time token is `anonymous`, with
    `request-credential`, and needs a place on the platform's list.
  - The internal contract `brix.internal.platform.auth-flow` is gone.
    `brix.internal.platform.identity-administration` is 2.0.0 and only lists the administrators.
  - platform-identity's migration V012 drops the indexes `idx_sys_identity_email_verified` and
    `idx_sys_identity_last_login` of `sys_identity`. It stops when it waits more than 10 seconds for its table's lock,
    such as during a backup; then it changes nothing, the host does not start, and it runs again at the next start.
    Meanwhile every request with a token waits as well, also on a host of the version before: update while no backup runs.
  - Nothing reads the columns `email_verified`, `password_must_change`, `failed_login_count` and `locked_until` of
    `sys_identity` any more. No version of the platform with this table has set `password_must_change`. If somebody set it
    by hand to keep an account out, set its `status` to `DISABLED` before the update: the hosted login no longer stops at
    that column.
  - platform-identity's migration V014 drops these four columns, `idx_sys_identity_locked_until` with the last one, and
    `idx_sys_identity_status`, which no query uses. A version that has the login with a password does not run on the
    result: go back to one with a backup of the database from before. V014 waits for its table as V012 does.
  - The passwords and the authenticator apps with which administrators signed in stay in `sys_identity`. To do after the
    update: clear them as the runbook `docs/ops/platform-administrators.md` says. Whoever is an employee of a tenant as
    well keeps theirs, because they sign in there with them.
  - The code does not know the role `BOOTSTRAP` of a platform grant any more. No version with this table's present
    migrations has made such a grant. If `SELECT id, identity_id FROM sys_platform_admin WHERE role = 'BOOTSTRAP'` finds
    one all the same, delete it before the update: the console's list of the administrators does not open while it is
    there. No new administrator can have the mail address of its account in `sys_identity`.
    Nothing writes the audit actions `BOOTSTRAP_ADMIN_DEACTIVATED` and `IDENTITY_DISABLED` any more; they stay for old
    records.
- **`AuthCapability.hasPermission`, `hasAllPermissions` and `hasAnyPermission`** (multi-tenant T-30 and
  BRX-TENANT-CONTRACT-007; standard-link plan item 19 of 22, D415). They read the caller's token, and a tenant caller's
  token names no permission, so a plugin that asked was told no whatever the caller may do. No plugin asked. In a
  handler ask the invocation: `access().permissions()` has those of the endpoint's declared permissions that the caller
  holds, whoever calls. Browser code keeps `useAuth().hasPermission`, which reads the session.
- **The lookup of a first owner's invitation without its tenant** (standard-link plan §11.1, point 45x-14). The internal
  contract `TenantAdministration` is 3.0.0, and platform-admin requires `>=3.0.0 <4.0.0`.
  `latestFirstOwnerInvitation(Long)`, deprecated since 1.1.0, is gone: a bare id names no target tenant, so the runtime
  bound none and refused the call. Use `latestFirstOwnerInvitation(FirstOwnerInvitationLookup)`, as platform-admin does.
  A provider writes every method itself: the two that 1.1.0 had added with a default have none any more. The member is
  removed before the end of its deprecation, under exemption EX-2026-022, which ends with it: this SDK has never been
  released.
- **The second copies in a message on its way** (standard-link plan §11.1, point 45z).
  - A command's payload column, and with it the `payload` of its Kafka record, no longer names the command type as
    `idempotencyScope`. Only a host from before point 45n-2 read it: it parks a command of this version, so none may run
    beside this version or take over from it.
  - A Kafka record no longer repeats its envelope in eleven headers, `messageId`, `eventId`, `messageKind`,
    `eventType`, `schemaVersion`, `reliability`, `producerPluginId`, `scope`, `tenantId`, `correlationId` and
    `causationId`: nothing in the platform read them. The record's value has them all, under the same names; a tool of
    your own that read a header reads the value. The headers keep the trace, `traceparent` and `tracestate`, where
    tracing tools look for it, and a parked record keeps the ones that say why, when and from where it was parked.
- **What only the embedded host used** (standard-link plan §11.1, point 45y). That host of brix-enterprise ran nowhere:
  it had no database and no Kafka, so no plugin that keeps data or exchanges messages could run on it, and nobody could
  sign in. It is gone, and so are `infra-adapter-simple`, a state store and locks in the memory of one process, with the
  settings under `brix.infra.simple`, and `AbstractShellProperties` of platform-common-starter. The runtime keeps the
  host mode `EMBEDDED`, which the root blueprint describes (BRX-RS-HOST-005, LIFE-018).
- **The empty defaults of the message stores, and the messaging parts' forms only tests used** (standard-link plan
  §11.1, point 45x-7).
  - `OutboxMessageStore`, `EventInboxStore`, `OwnerCommandIdempotency` and `CommandProviders` have no default methods. A
    store that did not write one lost a wait, an outcome or a cleaning without a word. An adapter of your own says what
    each does; `MessagingPortsTest` keeps it so.
  - `OutboxMessageStore.append`, which no owner's bus called, and `claimDue` without the types to leave out are gone.
  - `OutboxRelay`, `OutboxRelayGroup`, `OutboxRelayManagedResource`, `OutboxRelayPolicy`, `MessageRetention`,
    `EventDelivery` and `CommandDelivery` have the constructors the host calls. The shorter ones left out the tracing,
    the meters or the answers kept for endpoints.
  - `EventDelivery.deliverToAll`, `CommandDelivery.deliver`, which only the in-process test double called,
    `CommandDelivery.providedCommandTypes`, `OutboxRelayPolicy.defaults` and `CommandMessages.encode` without a user
    are gone. A `ConsumedSubscription` names its kind.
  - `KafkaHealthIndicator` takes its timeout from the settings. infra-adapter-kafka-core no longer names Micrometer,
    which it does not use.
- **The runtime's ways to build and start a host that only tests used** (standard-link plan §11.1, point 45x-6). Each
  left out something a host has, so a test could pass on a host nobody runs. A test builds the parts as the
  auto-configuration does and starts them with `HostBootstrapCoordinator`.
  - `PluginRuntimeManager`, `DefaultPluginContext`, `DefaultPluginEndpointDispatcher`, `RuntimeShellEndpointController`,
    `InternalContractBinder` and `ServiceLoaderInternalContractProviderDiscovery` have the one constructor the host
    calls. `PluginRuntimeManager` takes no endpoint dispatcher: the coordinator publishes and clears the routes.
  - `PluginRuntimeManager.start()` and `new RuntimeShellBootstrap(PluginRuntimeManager)`, the start without operational
    modules, are gone.
  - `PluginEndpointDispatcher.replaceSnapshot(routes)`, which published routes without the tenants' grants, is gone,
    with `none()`. So is `EndpointInvocationBoundary.invoke(route, call)`, which dropped the verified invocation, with
    `direct()`; a boundary says itself what `inOwner` does.
  - A plugin's command client always knows the host's command providers. Given none, it had checked neither the owner's
    access policy nor whether an owner is there.
  - `ExternalHttpRuntime.none()`, `ExternalServiceDirectory.empty()` and `Limits.defaults()` of `TaskPolicies` and
    `ExternalHttpPolicies` repeated what `ExternalHttpProperties` and `TaskProperties` hold.
- **The names a plugin manifest had before its schema, in the runtime's model of it** (standard-link plan §11.1,
  point 45x-5). No manifest could use them any more, so whoever read them found nothing.
  - `PluginManifest` has no `routes`, an endpoint no `id`, `handler` or `accessPolicy`, a query or command no `id`,
    `schema`, `handler`, `availability`, `idempotency` or `authorization`, an event no `id` or `schema`, and
    `internalContracts` no `requires`, with the type `PluginManifest.RequiredInternalContract`.
  - `PluginManifestLoader.loadActiveFromClasspath(ClassLoader)` took the first manifest it found, whoever's it was.
    `loadActiveFromClasspath(Class)` and `findActiveFromClasspath(Class)` take the manifest of the type's artifact.
- **The records of the descriptor before the plugin manifest** (standard-link plan §11.1, point 45x-4). The governance
  registry's `legacyTerms` and its status `legacy/migration-only`, which nothing read, are gone, and so is the module
  `io.brix:clean-baseline-scan`, the source scan of the move to v3.0.10 that nothing ran.
- **`create-brix`'s old templates and commands** (standard-link plan §11.1, point 45x-3). `create-brix` generates a
  governed plugin, operational or UI module (`create-brix phase7 <kind> <name>`) and nothing else.
  - The commands `app`, `add-module`, `plugin` and `service` are gone, with `generateApp`, `generatePlugin`,
    `generateService` and their types. Since Runtime Shell v3.0.10 they only failed. The package still shipped their
    131 templates, which made Spring controllers, `module-manifest.yaml` and an outbox table of the plugin's own.
  - `legacy-scan`, `scanLegacyScaffold` and `writeLegacyScanReport`, which looked for what those templates had made, are
    gone. The Architecture Guard and the ESLint presets check a module, whatever made it.
  - A new module no longer gets `migration/phase7-migration-plan.yaml`, a plan for moving an old module, and its README
    says how to check the module instead. `--no-migration-plan` and `writeMigrationPlan` are gone.
- **Rules of the guard that no profile ran, so that they checked nothing** (standard-link plan §11.1, point 45x-2).
  - `NoEnterpriseToPlatformAdminRule` alone kept a plugin out of platform-admin, and nobody ran it; of the platform's
    other modules only platform-tenant's tables were guarded. `NoPlatformInternalsRule`, in the plugin profile, takes
    the place of it and of `NoPlatformTenantRelationshipAccessRule`: of the platform's modules a plugin uses only their
    `api` packages (root BRX-RS-LAYER-004). No plugin of either repository reaches further.
  - Gone, as another rule, Maven or the runtime refuses the same: `WhitelistDependencyRule` with
    `ArchitectureGuardConfig` and the system property `brix.architecture.plugin-pattern`;
    `AdapterIsolationRule.publicInterfaceNoThirdPartyTypes`; of `DataOwnershipRule` everything but
    `noCrossPluginRepositoryAccess`; `NoCyclicDependencyRule.noCyclesBetweenPlugins` and `noCyclesBetweenAdapters`;
    `NoDirectPluginDependencyRule.forPlugin`; `OutboxConsistencyRule.noDirectRabbitConnectionUsage`,
    `noLegacyL2cOutboxSsoTTypes` and `check`; `SecurityBoundaryRule.noCustomAuthImplementation` and
    `noHardcodedCredentials`; and the second names `rule()` of `NoCyclicDependencyRule`, `OnlyRuntimeSdkApiRule` and
    `SecurityBoundaryRule`. The guard's `EveryRuleRunsTest` fails the build when a rule runs in no profile.
  - The rules' messages say what the SDK has: a plugin publishes with `EventBusCapability.publishIntegration()`,
    declares its subscriptions in its manifest and keeps state with `StateStoreCapability`. They named
    `EventBusCapability.subscribe()` and `CacheCapability`, which do not exist.
- **A plugin written for a container no longer passes the guard, and the lists and the profile of the old plugins are
  gone** (root BRX-RS-MANIFEST-016, MANIFEST-021; standard-link plan §11.1, point 45x-1).
  - `NoContainerAssemblyRule` of the plugin profile refuses what only a container acts on: of Spring everything but its
    plain libraries, Spring Data's declarative repositories and the few types that still put the platform's own plugins
    together; servlets and their filters, JAX-RS, WebSocket endpoints; injection, lifecycle callbacks, interceptors,
    aspects and Bean Validation. In a plugin `@Cacheable`, `@PostConstruct` and `@Service` do nothing, and nobody is
    told; a servlet filter or a `@ControllerAdvice` would handle the host's requests outside the runtime. No plugin
    module of either repository uses any of it.
  - A module can no longer list classes that the rules on Spring's transactions, the container's repositories, the
    persistence whitelist, controllers and an api's contract types let through: no module had such a list any more. The
    lists for `@Value`, JWT libraries and Spring Security crypto stay, for platform-auth, platform-identity and
    platform-tenant.
  - `BrixArchitectureRules.coreProfileV2()` is gone with `CoreProfileV2` and `CoreSpringBoundaryRule`: a core module
    runs `pluginProfile()`, which refuses all it refused.
- **The front end's view mode and tenant configuration** (multi-tenant BRX-TENANT-CONTRACT-002; standard-link plan
  §11.1, point 45w-4). No web host provided either, so a component that used one failed. The packages on npm (1.0.0)
  have none of it.
  - `@brix-sdk/runtime-sdk-api-web`: `ViewModeCapability`, `ViewModeCapabilityType`, `VIEW_MODE_PLATFORM_ADMIN`,
    `VIEW_MODE_TENANT_ACTOR` and `VIEW_MODE_TENANT_SUBJECT`; `TenantConfigCapability` and `TenantConfigCapabilityType`;
    and the types only they used. `@brix-sdk/runtime-sdk-react`: `useViewMode` and `useTenantConfig`.
  - `requiredViewMode` and `viewModeChecker` of the routes of `platform-navigation-web`, `platform-router-web` and
    `platform-frame-web`: a route is gated by its `permission`, and the server checks each request. And `setToken` of
    the service of `platform-auth-service-web`, which put in the token of the view one switched to.
- **What nobody used in the platform's modules** (standard-link plan §11.1, point 45w-2). A host answers as before.
  - `platform-common`: `PageRequest`, `PageResponse`, `IdGenerator`, `JsonUtils`, `PlatformMarker`; of
    `PlatformErrorCode` the codes that no answer carried, with its methods; of `ApiResponse` everything but the host's
    error answer: it has no type parameter, and no `data`, `details` or `traceId`, which were never sent.
  - `platform-common-starter`: the Flyway customization, its check for equal versions and the settings below
    `brix.flyway` and `brix.service`, which only ran with Spring Boot's own Flyway: `infra-adapter-database` runs the
    migrations that the manifests declare. And the log of slow SQL of the `dev` profile, with the settings below
    `brix.datasource.slow-query`: the library it needs was in no host.
  - Bean Validation: the annotations on the requests of `platform-admin` and on `CreateTenantRequest`, and the library
    in a host. Nothing ran them. The HTTP Dispatcher checks each request against its JSON schema, and the identity
    module a new password against its rules. A host that uses Bean Validation in its own code adds
    `spring-boot-starter-validation` itself.
  - Requests and answers of `platform-admin` that no entry has; `CreateTenantRequest.ownerIdentityId`, which was only
    there to be refused: the first owner comes with an invitation.
  - 45 queries of the tenant and identity repositories, `platform-auth`'s `AuditAction`, and the questions that nobody
    asked `AuthenticatedUser` and `SecurityContextHolder`, `hasPermission` among them: a permission is judged by the
    runtime, before the handler.
- **Four modules no host had and no other module needed** (standard-link plan §11.1, point 45w-1).
  - `platform-observability`: health checks for plugins registered as Spring beans, which a plugin is not any more (root
    BRX-RS-LIFE-004: its `health()` answers); a filter that took a trace from any caller's headers; and metrics read
    from a table that is gone. The runtime traces, measures and checks plugins itself.
  - `platform-config`, whose refresh did nothing, and `infra-adapter-config`, which gave a plugin the host's whole
    configuration by name. With it go `ConfigStoreCapability` and `ConfigNotFoundException` of `runtime-sdk-api`, which
    nothing else implemented or used, without a deprecation, under exemption EX-2026-022. The root's capability for a
    plugin's settings, `ConfigCapability` (BRX-RS-CAP-001), is not there yet. 
  - `platform-auth-reactive`, an older sign-in with Google that put the user's data into the address it redirected to,
    with `OAuth2UserInfo`, `OAuth2Exception` and `PkceGenerationException` of `platform-auth`. Staff sign in through the
    hosted login.
  - `CommonsProfile.KNOWN_REDIS_CLIENTS`: the last platform classes that used Redis themselves were in two of these
    modules, so `noRedisDependency` takes no list any more.
- **`NotificationCapability.sendSetupLink`** (root BRX-RS-ERROR-017; standard-link plan §11.1, point 45v-11). It sent
  two of the platform's templates by a purpose code, and `send` fell back to it by default, so a provider could leave
  `send` out and fail for every other template. Nothing called it. A provider writes `send`, the one way to send. It is
  removed without a deprecation, under exemption EX-2026-022.
- **The older ways to issue a token** (multi-tenant §8, super-admin BRX-SA-AUTH-001, identity-auth BRX-IA-SESSION-001
  and -003; standard-link plan §11.1, point 45v-10). Nothing used them, so no login changes. They are removed without
  a deprecation, under exemption EX-2026-022.
  - `JwtIssuerCapability.issuePlatformAdminViewToken` with `PlatformAdminViewTokenRequest`, a platform administrator's
    token that named a tenant, and `platform-auth`'s `AuthenticatedUser.getOriginalSub()`, `setOriginalSub` and
    `isImpersonating()`, which read it.
  - `issueSubjectAccessToken` with `SubjectTokenRequest`, and `issueActorAccessToken(ActorTokenRequest)`: both signed an
    access token that does not say how and when its identity signed in, and that could outlive the 15 minutes an access
    token may live. An actor's token is issued with its `AuthenticationContext`. A subject's comes back in that form
    with a login for subjects; a host verifies one as before.
  - `ActorTokenRequest.permissions`, which no token carried, `IdentityTokenRequest.jti`, which nobody gave, and the
    shorter constructors, which left out a token's context.
  - The default bodies of `issueActorAccessToken`, `issueOidcIdToken` and `publicJwkSet`: an issuer provides them.
  - A request without what its token is checked by cannot be made: the identity, the tenant, the member with its type
    and its context, the administrator with its role, and the bootstrap session.
- **The lookups of `TenantAccessCapability` that named no tenant, and methods that nobody called** (multi-tenant §6.3,
  §6.4; standard-link plan §11.1, point 45v-9). `getActiveMemberships(Long)`, `getActivePrincipalships`,
  `findMembershipByContextId`, `findPrincipalshipByContextId`, `findPrincipalship`, `touchMemberAccess` and
  `touchPrincipalAccess` are gone; `getActiveMemberships(Long, DiscoveryContext)`, `findMembershipByContext` and
  `findPrincipalshipByContext` have no fallback to them any more, so an implementation provides them. A discovery whose
  context is `null` reaches no tenant and fails with `persistence.tenant_scope_required`, and a `DiscoveryContext`
  names its purpose and its entry (a letter first, then letters, digits and hyphens, all lower-case, 32 at most) or
  cannot be made. `IdentityAccountCapability` loses `updatePasswordHash` and `incrementTokenVersion`, which no entry
  used: a password is set in a credential setup.
- **`AuthContextCapability`, the older name of `AuthCapability`, and its check of a role name** (super-admin
  BRX-SA-AUTH-006, multi-tenant T-29 and BRX-TENANT-CONTRACT-007; standard-link plan §11.1, point 45v-8).
  `AuthCapability` declares its own methods, without `hasRole` and without `getAuthorizedScopes`, which was always
  empty. With them go `DataScope` and `TenantAwarePrincipal`: `getUserId()` and `getTenantId()` are
  `AuthenticatedPrincipal`'s own. A host that names the older type under `brix.capability.required` does not start:
  name `AuthCapability`. Authorize on a permission code. In a handler the invocation's `access()` says which of the
  endpoint's declared permissions the caller holds and, for a tenant caller, the data scope of each.
  `platform-auth`'s `AuthenticatedUser` has no `getRoles()` and `setRoles(...)` any more: nothing read the role names.
  `infra-adapter-simple` loses `DelegatedAuthContextCapability`, the package `io.infra.adapter.simple.auth`, the
  settings below `brix.infra.simple.delegated-auth` and `infra.adapter.simple.delegated-auth.enabled`: nothing ever
  handed it a token, so it authenticated nobody.
- **The module `infra-adapter-fallback`** (root BRX-RS-BOOT-003, BRX-RS-RESILIENCE-005; standard-link plan §11.1, point
  45v-7): stand-ins that a host got for a capability it did not have, so that a plugin that required it started all the
  same. `FallbackAuthContextCapability` allowed everything, `FallbackObservabilityCapability` wrote log lines and
  `FallbackConfigStoreCapability` read any system property or environment variable. With it go
  `CapabilityLevel.FALLBACK` and the setting `brix.fallback.auth.enabled`: delete the setting. Take
  `ObservabilityCapability` out of a host's `brix.capability.required`, or give the host its adapter,
  `infra-adapter-otel` with `brix.infra.otel.enabled=true`. Take `ConfigStoreCapability` out: it is gone (point 45w-1).
- **`ResilienceCapability` and the module `infra-adapter-resilience`** (root BRX-RS-CAP-001; standard-link plan §11.1,
  point 45v-6), with `CircuitBreakerState`, `CircuitBreakerOpenException`, `RateLimitExceededException`, the settings
  below `brix.infra.resilience` and `FallbackResilienceCapability` of `infra-adapter-fallback`, which let every call
  through. The runtime protects a call itself: declare a query or an external service, and it holds the call to a
  deadline, sends again only what may be sent again, and opens a circuit breaker while calls keep failing (see
  [Queries](../guides/queries.md) and [External Services](../guides/external-services.md)).
- **`DataAccessCapability` and the module `infra-adapter-dataaccess`** (root BRX-RS-CAP-001, BRX-RS-MANIFEST-022;
  standard-link plan §11.1, point 45v-5), with `DataAccessRecordBuilder` and the settings below `brix.dataaccess`. It
  checked permissions inside the plugin; the runtime does that before the handler, from the endpoint's
  `authorization`, and a handler finds the scope of each permission in its `AccessDecision`. Reads and writes go
  through `PersistenceCapability`, not through this: the pages that said otherwise are corrected.
- **`DatabaseCapability`, which told a plugin the database's dialect and schema** (root BRX-RS-DATA-041; standard-link
  plan §11.1, point 45v-4), with `DatabaseDialect`, and in `infra-adapter-database` `HikariDatabaseCapability`,
  `DatabaseProperties` and the pool the adapter made from `brix.infra.database.url`. Delete the settings `dialect`,
  `url`, `username`, `password`, `database-name`, `schema-name` and `hikari.*` below `brix.infra.database`: a host's
  database is `spring.datasource`. A plugin reaches its data through `PersistenceCapability`. The adapter keeps the
  migrations, the detection of a lost host, the pool's health and its metrics, and `brix.infra.database.enabled`.
- **`SchedulingCapability`, the scheduler inside one process** (root BRX-RS-MANIFEST-026; standard-link plan §11.1,
  point 45v-3), with `ScheduledTaskHandle`, `InMemorySchedulingCapability` of `infra-adapter-simple` and the setting
  `brix.infra.simple.scheduling.pool-size`: delete the setting. A task comes only from the manifest: declare it under
  `tasks.provides` and implement `ManagedTask` (see [Tasks](../guides/tasks.md)). The guard's plugin profile no longer
  names the two types; it refuses threads, timers and schedulers as before.
- **`HttpCapability` in Java, the HTTP client that takes any URL** (root BRX-RS-ERROR-014, §4.7; standard-link plan
  §11.1, point 45v-2), with `HttpCapabilityException`, `JdkHttpCapability` of `infra-adapter-simple`, and
  `AbstractJdkHttpCapability` and `FallbackHttpCapability` of `infra-adapter-fallback`. Declare the service under
  `externalServices` and call it through `ExternalHttpCapability` (see
  [External Services](../guides/external-services.md)). `infra-adapter-simple` no longer brings `infra-adapter-fallback`
  with it: a host that wants both names both. The TypeScript `HttpCapability` stays.
- **Capability types that nobody implemented or used** (root BRX-RS-CAP-001, multi-tenant BRX-TENANT-CONTRACT-002;
  standard-link plan §11.1, point 45v-1). `runtime-sdk-api` loses `AuthorizationCapability` with
  `ObjectAccessDeniedException`, `BusinessObjectCapability` with `BusinessObjectSummary`, `IdentityTenantCapability`,
  `TenantCapability`, `TenantConfigCapability`, `TenantDirectoryCapability`, `TenantProvisioningCapability`,
  `TenantQuotaCapability`, and `ViewModeCapability` with its two exceptions. No host provided one, so a plugin that
  required one did not start. The runtime checks an endpoint's permissions before the handler, and a handler finds the
  scope of each in its `AccessDecision`. Whether a member or principal belongs to the caller's tenant is the typed query
  `platform-tenant.tenant-reference` of `platform-tenant-api`. The TypeScript `TenantCapability` stays.
- **What an invocation held beside its typed content, and every shorter way to make one** (root §5.4,
  BRX-RS-MANIFEST-028; standard-link plan §11.1, point 45u-6).
  - `EndpointInvocation` loses `pathVariables()`, `queryParameters()`, `headers()` and `withBody`. The first two gave a
    handler the call's parameters once more, as the caller wrote them, and with them the query of a `POST`, `PUT` or
    `PATCH`, which nothing checks. Declare a parameter in the request schema and read it from `body()`.
  - `EndpointInvocation`, `CommandInvocation` and `AccessDecision` each have one constructor, the record's own. The
    shorter ones stood for runtimes from before 3.3.0. A unit test names every value, as the
    [backend guide](../guides/backend-development.md) shows.
  - Those three and `TaskInvocation` refuse `null` where they put a default in its place: no access decision, the
    command's own key, an empty `Optional`.
- **`io.runtime.sdk.plugin.EndpointResponse`** (root §5.4; standard-link plan §11.1, point 45u-5). A handler returned it
  to choose the HTTP status itself, which the manifest's `response.status` says. Since point 45k-2a the runtime took one
  for the answer's body: it did not look at it for a `204`, and any other call got 500 `platform.unknown`, unless the
  response schema let the members `status` and `body` through. Return the answer itself, as the response schema
  describes it.
  - The runtime keeps an `EndpointResponse` of its own in `io.runtime.orchestrator.endpoint`. Its body is a `JsonNode`,
    and a third member, `replayed`, says that an earlier call with the same idempotency key did the work.
  - `PluginEndpointDispatcher.invoke` and `EndpointInvocationBoundary.invoke` return it, where they returned an
    `Object`, and the boundary runs a `Supplier<EndpointResponse>`. A host's own dispatcher says the status of each
    answer. An object of another type was answered 200, and so was `null`, which is a failure now.
- **The 3.0.0 module model in the SDK** (root BRX-RS-MANIFEST-003, MANIFEST-020, CAP-025; standard-link plan §11.1,
  point 45u-3). The runtime's half of it had already gone (see below), so a module written with these types never
  started. `runtime-sdk-api` loses the packages `io.runtime.sdk.context` (`RuntimeContext`), `io.runtime.sdk.support`
  (`AbstractModule`, `ModuleState`, `ModuleInitializationException`, `ModuleStartupException`) and `io.runtime.sdk.host`
  (`Host`, `HostType`), the annotations `@Module` and `io.runtime.sdk.annotation.EventHandler`, and
  `LifecycleCapability` with `ModuleMetadata` and `HealthStatus`. A plugin is a `BrixPlugin`: it binds its handlers in
  `configure`, takes its capabilities from its `PluginContext`, publishes through its own `EventBusCapability` and
  reports its `BrixHealth`. What only spoke of these types goes too: the guard's `NoLegacyEventBusRule` with the
  `legacy-event-bus-callers.txt` lists it read, its `MarkerBasedPluginRule`, which no profile ran, and the schema of
  `module-manifest.yaml`.
- **Public types that nothing used** (standard-link plan §11.1, point 45u-2): the package `io.runtime.sdk.tracing`
  (`CapabilityInvocation`, `CapabilityMetricsExporter`) with infra-adapter-otel's `OTelCapabilityMetricsExporter`, which
  nobody ever called, so its five meters never had a value; `PluginHealth`, where the runtime uses `BrixHealth`;
  `PluginStartException`, where any exception of `onStart` fails the plugin; and the annotation `@InternalApi`.
- **The binds that took a handler instead of its factory** (root BRX-RS-MANIFEST-011, MANIFEST-013; standard-link plan
  §11.1, point 45u-1): `bindEndpoint`, `bindQueryHandler`, `bindCommandHandler` and `bindTask` of
  `PluginBootstrapContext`, deprecated since 3.3.0. A handler made in `configure` could not reach its capabilities. The
  five factory binds are abstract now, so a test's own bootstrap context implements them all.
- **Error codes, constructors and an exception that nothing raised** (root BRX-RS-ERROR-007, ERROR-013; standard-link
  plan §11.1, point 45t-5). `command.handler_offline` (`CommandSubmitException.Code.HANDLER_OFFLINE`): an owner that is
  not on the host is `command.provider_missing`. `event.send_failed` came from the host's direct bus, gone too, and
  `event.publish_failed` only from the three constructors of `EventPublishException` that took a text and dropped it;
  they are gone with `getEventId()`: read the id from the event you published. `CommandEnvelope` has no constructor
  without the user a command was sent for, and infra-adapter-kafka-core no `EventSerializationException`.
- **An event's own correlation, causation and trace** (root BRX-RS-MESSAGE-021; standard-link plan §11.1, point 45t-4).
  `getCorrelationId`, `getCausationId` and `getTraceId` of `IntegrationEvent` are gone with their setters. The runtime
  takes the trace of an event or a command, `tracestate` included, from the call it runs, and starts a new one outside
  any call. It no longer reads `traceparent`, `tracestate` and `correlationId` from the logging context, where a host's
  filter may have put a caller's headers unchecked. A message is correlated by its own id, as it was on a host without
  such a filter.
  `getEventId()` and `getTimestamp()` are final, and `eventTypeId()` and `payload()` are abstract: the default type came
  from the class name, and the default payload threw. So the refusal `occurred_at_missing` cannot happen any more. An
  event whose `payload()` is null is refused with `payload_missing` whatever its schema says, and one without a type as
  `not_declared`; an exception that one of the event's own methods throws comes out of the publish call as it is.
- **What an `IntegrationEvent` said and nobody read** (root BRX-RS-MESSAGE-021; standard-link plan §11.1, point 45t-3).
  Its source module, its class name as `getEventType()`, `getVersion()`, `getSchemaVersion()` with its setters,
  `MIN_SUPPORTED_SCHEMA_VERSION`, `getTargetModules()`, `getMetadata()` and `Serializable` are gone, and so are
  `@SchemaVersion`, `@CriticalEvent`, `PrincipalJoinedEvent` and `PrincipalLeftEvent`. The runtime takes the producer
  from the plugin, and the version, the reliability and the subscribers from the manifests. An event is made with
  `super(tenantId)`, a `long`, for its tenant, or with `super(EventScope.PLATFORM)` for none, so leaving the tenant out
  does not compile; `setTenantId` and `withTenantId` are gone, and `scope()` and `getTenantId()` are final. So the
  refusals `platform_with_tenant`, `tenant_not_numeric` and `scope_invalid` of `event.invalid` cannot happen any more.
  `SOURCE_MODULE` of `TenantFirstOwnerAcceptedEvent` and `IdentityAuditFactRecordedEvent` goes too, and
  `runtime-sdk-api` no longer brings `jakarta.annotation-api`.
- **`EventBusCapability.publish(DomainEvent)` and `DomainEvent`** (root §6.1; standard-link plan §11.1, point 45t-2). A
  domain event stays inside its plugin, and the runtime refused every one with `event.invalid`. Call your own code for
  what only your plugin needs to know, and publish an `IntegrationEvent` for the rest. `AbstractModule.publishEvent`,
  deprecated since 3.3.0, goes with it, and a test double of the bus implements `publishIntegration` only.
- **`CommandCapability.submit(CommandRequest)` and `CommandRequest`** (root A-22, BRX-RS-MESSAGE-009; standard-link plan
  §11.1, point 45t-1). They named a command by a string and a tenant by hand. The runtime then guessed the contract
  version from the manifest's range, and checked neither the request's schema nor whether the owner is on the host and
  lets the user send the command. Send a command with `CommandCapability.client(...)` and the owner's generated
  `CommandType`; `client` and `CommandClient.status` are abstract now, so a test double implements both. In the
  Runtime's own interfaces `OwnerPersistenceProvider.commandBusFor` returns the `CommandSender`, whose `send` takes an
  `OutgoingCommand` and which is a `SentCommands` as well. The guard's rule
  `GeneratedContractClientsRule.noStringCommandGateway` goes with what it refused.
- **The switches that turned the owners' persistence checks off** (root BRX-RS-DATA-031, BRX-RS-DATA-035; standard-link
  plan §11.1, point 45s-4). `brix.persistence.enabled` and `brix.persistence.schema-validation` have no effect any more;
  remove them. A host with the persistence adapter gives every owner its unit of work and checks its tables against the
  database at start. One that has no database leaves the adapter out of its dependencies.
- **The older login's refresh tokens and selection tickets** (root BRX-RS-DATA-025; standard-link plan §11.1, point
  45q-3). `platform-auth` kept both in tables of its own, through Spring Data repositories that the host's container
  built. Nothing used them since the older password login went (below). The hosted login has refresh tokens and one-time
  tickets of its own. The public types are removed without a deprecation, under exemption EX-2026-022.
  - `RefreshTokenCapability`, with `platform-auth`'s packages `io.brix.platform.auth.refresh` and
    `io.brix.platform.auth.ticket`. A host has no bean of either any more, and `platform-auth` needs no Spring Data.
    In a host where nothing else asked for repositories, Spring Boot's own scan now looks for them in the packages of
    the host's application class.
  - `JwtIssuerCapability.AUDIENCE_REFRESH` and `platform-auth`'s `TokenType.REFRESH`: the platform signs no refresh
    token, so a token that calls itself one is refused like any other of an unknown type.
  - The tables `auth_context_selection_ticket` and `auth_refresh_token` go in migrations of their own, V6 and V7 of
    `platform-auth` (point 45q-4), with whatever they hold: no host takes a ticket or token from them any more. Each
    stops when it waits more than 10 seconds for its table's lock, such as during a backup; then it changes nothing,
    the host does not start, and it runs again at the next start. A host from before point 45q-3 checks at start that
    both tables are there, so it does not start on this database any more: to go back that far, first create both
    again, empty, with the statements V1 has for them. A later upgrade then leaves them there; drop them by hand.
- **The older password login** (identity-auth BRX-IA-FLOW-006; standard-link plan §11.1, point 45q-2).
  `AuthFlowCapability` still had entries that take anybody's password on the way to a tenant's token, and one that
  changes a password. Nothing called them, and none got as far as such a token any more: each ended in a call to the
  tenant module that names no tenant, which the runtime refuses, or asked for a current tenant, which a host no longer
  has. Staff sign in through the hosted login, which has one-time tickets and refresh tokens of its own. The platform
  console's own login went later (above). The public types are removed without a deprecation, under exemption
  EX-2026-022.
  - The methods `login`, `loginActor`, `loginSubject`, `selectTenant`, `selectContext`, `refreshToken` and
    `changePassword`, with `SelectTenantCommand`, `SelectContextCommand`, `RefreshCommand`, `ChangePasswordCommand`,
    `TenantOption`, `LoginStatus.SELECT_TENANT`, the members `refreshToken` and `tenantOptions` of `LoginResult`, and
    the constructor `LoginCommand(String, String)`, which left out the caller's address.
  - The seven codes of `AuthFlowException` that only these methods used, `AUTH_NO_TENANT_ASSOCIATION`,
    `AUTH_TENANT_ACCESS_DENIED`, `AUTH_INVALID_REFRESH_TOKEN`, `AUTH_OLD_PASSWORD_MISMATCH`,
    `AUTH_PASSWORD_POLICY_VIOLATION`, `AUTH_IDENTITY_NOT_FOUND` and `AUTH_CONTEXT_SELECTION_TICKET_INVALID`, with its
    constructor that takes a cause, and `STALE_AUTHZ_VERSION`, which nothing used.
  - `platform-auth`'s `RbacResolver`, which it looked up in the host's container for the roles and permissions of a
    tenant login. No module had one.
- **Sign-in with a Google ID token** (identity-auth BRX-IA-CRED-006; standard-link plan §11.1, point 45q-1).
  `platform-auth` exchanged an ID token from Google for platform tokens through `OAuth2FederationCapability`. No plugin
  or host called it, and it could no longer finish: it found the account's tenants with a call that the runtime refuses
  without a tenant. Its beans were in every host with the identity and tenant modules. The public types are removed
  without a deprecation, under exemption EX-2026-022: this SDK has never been released.
  - `OAuth2FederationCapability`, with `platform-auth`'s `OAuth2FederationCapabilityImpl`, `GoogleIdTokenVerifier` and
    `OAuth2FederationAutoConfiguration`. Third-party sign-in comes back as one general layer of the identity provider
    (identity-auth milestone M3).
  - `ExternalHttpModules`, which let code in the host's container call any module's external services by naming the
    module. A plugin takes `ExternalHttpCapability` from its own `PluginContext`, as before.
  - `platform-auth` declares no external service. Nothing reads `platform.security.oauth2.google.client-id` or
    `identity.oauth2.google.client-id` any more. A host can drop `brix.external-services.google-oauth-jwks`: no module
    declares the service, though the host still checks its address at start like any other entry.
- **The Kafka adapter's switch for Spring's scheduling** (root BRX-RS-MANIFEST-029, BRX-RS-MANIFEST-030; standard-link
  plan §11.1, point 45p-2). `KafkaAutoConfiguration` carried `@EnableScheduling`, so in every host with the Kafka
  adapter Spring ran each bean's `@Scheduled` methods, a plugin's too, on a scheduler the runtime neither knows nor
  stops. No class of the runtime or of the modules in a host has such a method, so a host loses only Spring Boot's
  unused scheduler (`taskScheduler`). A plugin's periodic work is a task the runtime runs, see
  [Tasks](../guides/tasks.md). The three metric collectors of `platform-observability`, which no host used, went with
  that module (point 45w-1).
- **The Kafka adapter's clients as beans** (the event bus's row of root §4.7, BRX-RS-MANIFEST-029; standard-link plan
  §11.1, point 45p-1). `infra-adapter-kafka-core` registered its producer factory, `KafkaTemplate`, `KafkaAdmin`,
  `KafkaClientSettings`, `KafkaEventTopics` and `KafkaEventBroker`, so the container handed every other bean a raw
  client of the brokers. Now one object of the adapter owns them and closes them with the host, which still gets the
  relay's transport, the subscriptions' transport and the health check. A host that injected one of the six, or put its
  own in the place of one, can no longer do so: it sends events through the event bus and sets the clients up with
  `brix.infra.kafka.*`. The producer's client id (`<spring.application.name>-producer-1`) and the timer of the sends
  (`spring.kafka.template`, named `kafkaTemplate`) are as before.
- **`JwtValidator(JwtProperties)`** (platform-auth; standard-link plan §11.1, point 45m-2). A validator is built with
  the identity and the tenant module, whose checks end a token before it expires: `new JwtValidator(properties,
  identityAccountCapability, tenantAccessCapability)`, which refuses null for either. `SecurityServletAutoConfiguration`
  takes both as required beans: a host that verifies tokens (`platform.security.jwt.enabled`, on unless set to
  `false`) does not start without them, and one that verifies none starts without them.
- **`ManagedTask.run()`** (root BRX-RS-MANIFEST-027; standard-link plan §11.1, point 45k-3). `execute(TaskInvocation)`
  is the one method of `ManagedTask` and has no default that falls back on `run()`: a task implements it, or does not
  compile. The runtime's startup check for a task that implements neither method is gone with it. A task compiled
  against an earlier SDK that implements only `run()` fails at its first run: build it again, implementing `execute`.

- **Four exceptions of `platform-common` that nothing threw** (root BRX-RS-LAYER-008): `PlatformException`,
  `MissingRequiredCapabilityException`, `TenantRequiredException` and `TenantNotFoundException` in
  `io.brix.platform.common.exception`, with the code `TENANT_REQUIRED` (`TENANT-A-001`) of `PlatformErrorCode`. The
  handler of a plugin throws a `BrixException` whose code declares its category, see
  [Failures](../guides/endpoints.md#failures); a Spring controller of the host itself throws Spring's
  `ResponseStatusException`.
- **The interface document of a host and its Swagger UI** (root BRX-RS-LAYER-008, BRX-RS-MANIFEST-017).
  `platform-common-starter` brought springdoc into every web host, which answered `/v3/api-docs` and what belongs to
  it to everybody. `/swagger-ui.html` led to pages that the HTTP Dispatcher answers 404. The document described the
  controllers of the host itself: the login pages, the browser session and the Dispatcher as one wildcard. No endpoint
  of a plugin was in it. What those take and answer is in their manifest, with a JSON Schema for each request and
  response.
  - `OpenApiAutoConfiguration` and `OpenApiProperties` are gone, with the dependency on
    `springdoc-openapi-starter-webmvc-ui`; `platform-commons` manages no version of springdoc. Nothing reads the
    settings `brix.openapi.*` and `springdoc.*` any more: delete them.
- **The cache behind Spring's annotations, and the starter's message source** (root BRX-RS-RESILIENCE-003).
  `platform-common-starter` put both into every web host, and nothing used them.
  - `PlatformCacheAutoConfiguration` switched `@Cacheable` and its like on for the whole host and was to keep the
    entries in the host's `StateStoreCapability`. A host with the Redis adapter got Spring Boot's own Redis cache
    manager instead. Either way a plugin's annotation filled a cache that the runtime did not know and gave no quota.
    The package `io.brix.platform.starter.cache`, the settings `brix.cache.*` and the dependencies on
    `spring-boot-starter-cache` and `runtime-sdk-api` go with it. The starter gives a host no `CacheManager` any more,
    and `@Cacheable` and `@CacheEvict` in a plugin do nothing.
  - `I18nAutoConfiguration` and `I18nProperties` with the settings `brix.i18n.*`: no host named a bundle. One that
    translates its own texts gives their names to Spring Boot, `spring.messages.basename`.
- **The host's log line for every call, and the annotations `@Auditable` and `@CircuitProtected`** (root
  BRX-RS-LAYER-008). `platform-common-starter` logged an `[AUDIT]` line for every call of a Spring controller, the
  HTTP Dispatcher's among them. It took the user and the request id from the headers `X-User-ID` and `X-Request-ID` as
  the caller wrote them, signed in or not, and put them in front of the address the call came from, so that a caller
  could have the line name any user and any address. It said `SUCCESS` for a call the Dispatcher had refused, too.
  Nothing used the two annotations; `@Auditable` logged in the same way. Audit is platform-audit's, which reads none of
  those headers; calls are counted and traced, and Tomcat writes a line for each when you ask it to, see
  [Logging](../guides/deployment.md#logging).
  - Gone from `platform-common-starter`: the packages `io.brix.platform.starter.audit` and
    `io.brix.platform.starter.resilience`, and the loggers `AUDIT` and `AUDIT.ENHANCED`. Nothing reads the settings
    `brix.audit.enabled`, `brix.audit.enhanced.enabled` and `brix.resilience.*` any more: delete them.
  - `platform-common-starter` and `platform-tenant` no longer bring `spring-boot-starter-aspectj`. A module with an
    aspect of its own declares it itself.
- **The tenant and user a request names itself, and the headers for outbound calls** (root BRX-RS-MANIFEST-022,
  SECURITY-006). Nothing used them but a method of the older password login, which is gone, too. A handler reads the
  tenant and the caller the runtime verified from its invocation, such as `request.scope().tenantId()`.
  - In `platform-common-starter` the package `io.brix.platform.starter.header` (`TenantHeaderFilter`,
    `TenantContextHolder`, `PlatformHeaders`, `TraceHeaderInterceptor`, `ApiKeyAuthInterceptor`,
    `PlatformHeadersInterceptor`), `WebMvcAutoConfiguration` with its beans `tenantHeaderFilter`,
    `traceHeaderInterceptor`, `apiKeyAuthInterceptor`, `platformHeadersInterceptor` and `platformClientInterceptors`,
    and `baseUrl`, `apiKey` and `apiSecret` of `ServiceProperties`. Nothing reads the settings `brix.web.enabled`,
    `brix.web.tenant.enabled`, `brix.service.base-url`, `brix.service.api-key` and `brix.service.api-secret` any more:
    delete them.
  - In `platform-common` the package `io.brix.platform.common.tenant` (`TenantContext`, `TenantInfo`, `TenantFilter`)
    and the dependency on `spring-boot-starter-webmvc`, which only the filter needed. A module that took Spring MVC
    from there declares it itself.
  - In `platform-tenant` `TenantCapabilityImpl` and the setting `brix.tenant.default-id`, and with them, in
    `runtime-sdk-api`, the `TenantCapability` it implemented (point 45v-1). Nothing ever set its current tenant, so it
    threw or said there was none; what it did know, who the caller is, code reads from
    `AuthCapability.getCurrentPrincipal()`, which is `null` without a verified caller and an `AuthenticatedPrincipal`
    with one: `getUserId()`, `getTokenRole()`, `getTenantRoleType()` and `getTenantRefId()`.
  - In `@brix-sdk/infra-adapter-http-web` the option `tenantIdProvider`, which sent the header `X-Tenant-ID`.
- **The setting `brix.runtime-shell.runtime-version`** (root BRX-RS-HOST-017). Delete it: the host reads the version
  from the runtime it carries. `OperationalModuleRuntimeManager`'s constructor takes no version any more.
- **`io.runtime.orchestrator.internalcontract.BrixRange`**, whose static methods compared two texts. Use
  `io.runtime.manifest.version.BrixRange` in runtime-manifest: `BrixRange.parse(range).contains(version)`. A
  `PluginRuntimeDescriptor` is built with the range of runtime versions its plugin supports, and it and
  `OperationalModuleDescriptor` hold their ranges as `BrixRange`.
- **`PluginRuntimeManager.eventReliability(String)`**, which nothing outside it called, and the constructor of
  `ManifestValidationException` without the plugin's id.
- **Capability aliases** (root BRX-RS-CAP-005): `@Capability(aliases = …)`, `CapabilityDescriptor.getAliases()` and its
  builder's `aliases(…)`; `DefaultCapabilityRegistry.getByAlias` and `registerFromAnnotation`, which nothing called. An
  adapter deletes the member; a capability is found by its contract's type.
- **The older ways to the signed-in user in platform-auth**, which nothing called: `SecurityContextHolder`'s static
  `getContext`, `setContext` and `clearContext`, and `SimpleAuthContextCapability.getAuthenticatedUser`. Code reads the
  user from `AuthCapability`, or from its handler's invocation.
- **The 3.0.0 module model and the older event dispatcher** (root BRX-RS-MANIFEST-003, MANIFEST-020). Beside its
  plugins a host kept a module registry, a module lifecycle manager and a `RuntimeContext`, for modules written as
  `LifecycleCapability` beans. Nothing ever started those modules, and the only one a host had was the fallback
  adapter's, which did nothing. `ManifestDrivenEventDispatcher`, which was to call `@EventHandler` methods a
  `module-manifest.yaml` named, was never created. A plugin's server is a `BrixPlugin` with its
  `META-INF/brix/plugin-manifest.yaml`.
  - runtime-orchestrator loses its packages `registry`, `lifecycle` and `context`; `EventDispatcher`,
    `DefaultEventDispatcher`, `ManifestDrivenEventDispatcher` and their two exceptions; `CapabilityInvocationTracer`
    and `CapabilityTracingConfig`; and `OrchestratorMarker`. A host has no `RuntimeContext` bean any more: a plugin
    takes its capabilities from its `PluginContext`.
  - runtime-manifest keeps the plugin manifest only. `ModuleManifest` and the types of its parts, `ManifestLoader`,
    `YamlManifestLoader`, `ManifestValidator` and `DefaultManifestValidator` are gone; a `ValidationResult` holds
    errors and no warnings, which only that validator gave.
  - The settings `brix.capability.module-id` and `brix.capability.tenant-id` are gone; only that `RuntimeContext` read
    them.
  - No host offers `LifecycleCapability`: infra-adapter-fallback's `FallbackLifecycleCapability` is gone, and a plugin
    whose manifest requires it does not start. A plugin's lifecycle is its `BrixPlugin`.
- **Host beans injected into a plugin** (root BRX-RS-MANIFEST-016, MANIFEST-019). Before it read a plugin's manifest,
  the runtime passed the plugin to the host's Spring container, which filled its `@Autowired`, `@Value` and `@Resource`
  members. Such a member now stays empty. A plugin names the capabilities it needs in its manifest and takes them from
  its `PluginContext`; see [Backend Development](../guides/backend-development.md). `PluginRuntimeManager`'s
  constructors no longer take a `pluginInitializer`.
- **The registration with a "plugin engine", and the module `platform-gateway`** (root BRX-RS-MANIFEST-001,
  MANIFEST-021). At each start the common starter scanned the host for plugins' Spring controllers and JSON manifests
  and posted what it found to `/api/plugin-engine/register` at `brix.service.base-url`, or at port 80 of the host's own
  machine when no address was set; once accepted, it sent a heartbeat every 30 seconds. The service is no part of Brix,
  and no host had the gateway that was to route by its records. Plugins and their endpoints are known only to the
  runtime.
  - Gone are the module `platform-gateway`; the starter's package `io.brix.platform.starter.registration`,
    `ServiceRegistrationAutoConfiguration` and `PlatformApiProperties`; every `brix.api.*` setting; and
    `brix.service.heartbeat-interval`, `registration-enabled`, `registration-retry-count`,
    `registration-retry-interval`, `api-base-path` and `route-scan.*`. `brix.service.name`, `base-url`, `api-key` and
    `api-secret` stay for the starter's interceptors.
  - The starter scans no package any more. `WebControllerAutoConfiguration` names the one bean that only the scan had
    found: `GlobalExceptionHandler`, which every web host now has whatever its settings say.
  - A host no longer gets Spring WebFlux, its `WebClient` and Reactor Netty through the starter. One that uses them
    depends on `spring-boot-starter-webflux` itself.
- **The plugin registry endpoint `/api/plugins`** (root BRX-RS-MANIFEST-021, SECURITY-001; frontend
  BRX-FE-ROUTE-001). Every web host published it beside the HTTP dispatcher, without an access policy, to tell a front
  end which plugins exist. No front end asked: a web host takes its routes from its composition.
  - With it go the settings `brix.plugin-registry.enabled`, `host.mode` and `host.plugins.base-url`, and
    runtime-orchestrator's package `io.runtime.orchestrator.manifest` (`UIManifestLoader`,
    `MissingRequiredCapabilityException`, `PluginManifestValidationException`), which read and checked every plugin's
    manifest a second time at each start.
  - Its check of the required capabilities stopped the host even for an optional plugin. The runtime's own check stays:
    a missing capability fails the plugin that requires it, and the host only when it requires that plugin (root
    BRX-RS-CAP-005).
  - `@brix-sdk/runtime-orchestrator-web` loses what asked the endpoint and loaded what it named: `usePluginSystem`,
    `useWebUIRuntime`, `discoverPlugins`, `clearPluginCache`, `isDiscoveryServiceAvailable`, `loadAllManifests`,
    `aggregateMenus`, `aggregatePages`, `findPageById`, `fetchRuntimeAsset`, `fetchRuntimeAssetJson`,
    `probeRuntimeAsset`, `RuntimeAssetTransportError` and their types. A web host starts with `bootstrapFrontendHost`.
- **The JSON plugin manifest** (root BRX-RS-MANIFEST-001, MANIFEST-003). For an artifact without
  `META-INF/brix/plugin-manifest.yaml` the runtime still read `META-INF/plugin-manifest.json`, which no schema checked.
  Nothing in Brix had one. Now the YAML manifest is the only one.
  - A host does not start with a plugin manifest at another place on its class path:
    `META-INF/plugin-manifest.json`, `.yaml` or `.yml`, `META-INF/brix/plugin-manifest.json` or `.yml`. The failure
    names each file. Move such a manifest to `META-INF/brix/plugin-manifest.yaml`, written to its schema, or delete it.
  - The Architecture Guard's plugin profile fails the build of a module with such a file, and of one that publishes a
    `BrixPlugin` without its manifest. `PluginManifestResourceRule.rule()` replaces `validate(Path)` and
    `assertValid(Path)`, which no build called.
- **The host's direct event bus.** infra-adapter-kafka-core's `KafkaEventBusCapability`, its bean, its helper
  `IntegrationEventMetadataSupport`, the `brix.infra.module-id` setting and the bus's meters
  `brix.event.published.total`, `brix.event.publish.error` and `brix.event.publish.duration`. Nothing in Brix
  published through it any more: every plugin publishes through its own Owner bus (standard-link plan D249).
- **The in-memory and webhook event buses.** infra-adapter-simple's `InMemoryEventBusCapability` and its
  `brix.infra.simple.event-bus.*` settings, and the whole `infra-adapter-webhook` module (`HttpWebhookEventBus`, its
  signing and retries, `brix.infra.webhook.*`). Both were built only when a host switched them on, and no host did.
  Events go only through each plugin's Owner bus, and every host carries them over Kafka (standard-link plan D249,
  D250). infra-adapter-simple keeps its other in-memory capabilities and assembles no event bus. A host that listed
  `infra-adapter-webhook` drops the dependency. Architecture Guard's `ArchitectureLayers.INFRA_ADAPTER_WEBHOOK` goes
  with the module: every adapter package the guard names must exist. Pushing events to a third-party system will be
  a subscriber of the Owner bus, built when the first customer needs it.
- platform-tenant's `PrincipalAdmissionService`, its implementation, its bean and `AdmissionMode`: nothing called
  `admit`, and it published `PrincipalJoinedEvent` through the host's direct event bus, which is gone as well
  (standard-link plan D249).
- runtime-orchestrator's `io.runtime.orchestrator.manifest.PluginManifestValidator` and its copy of
  `plugin-manifest.schema.json`: the schema and its check are `io.runtime.manifest.validation.PluginManifestSchema` in
  runtime-manifest, which the runtime's loader uses.
- The no-argument constructor of platform-identity's and platform-tenant's `SnowflakeIdGenerator`, which guessed a
  worker id from the `WORKER_ID` or `HOSTNAME` environment variable, the MAC address or at random. Nothing called it:
  both modules pass the worker id they are configured with (`brix.identity.worker-id`, `brix.tenant.worker-id`).
- platform-identity's Spring event `BootstrapCompletionListener.IdentitySetupCompletedEvent` and its
  `@EventListener`: the platform setup already closed Bootstrap with a direct call, and the event made the listener
  check again in the same transaction, where it could only find the work done. The direct call stays.
- `authentication.mode: bootstrap-setup`: declare `required` with `policyRef: bootstrap-setup`. A declaration that
  still names the mode stops its module.
- `NoStringRoleLiteralRule`: it never checked anything. `noClasses()` inverted its condition, and it looked for
  literals in a source location, which is only a file name and line. In bytecode a role literal cannot be told from
  a `RoleCode` constant anyway. `NoRoleNameAuthorizationRule` takes its place.
- Architecture Guard rules that refused packages no module has, `io.runtime.sdk.impl`, `io.runtime.sdk.internal`
  and `io.runtime.sdk.api`: `OnlyRuntimeSdkApiRule.noRuntimeSdkImpl()` and `noRuntimeSdkInternal()`,
  `NoCyclicDependencyRule.sdkApiNotDependOnImpl()` and `SdkProfile.apiNotDependOnImpl`. The runtime's
  implementation, `io.runtime.orchestrator`, stays refused, by `OnlyRuntimeSdkApiRule.noRuntimeOrchestrator()`.
- `io.brix.platform.auth.RoleCode`: use `io.brix.platform.auth.api.RoleCode`. Bootstrap is no platform role; the
  bootstrap setup token keeps `BOOTSTRAP` as its role claim, now `PlatformPermissions.BOOTSTRAP_ROLE`.
- The ten catalog constants of `PlatformPermissions` (`ADMIN_READ`, `TENANT_READ` and the others): use
  `PermissionCode`. Tokens carry the same codes as before.
- platform-auth's role checks, which nothing used: the `@RequireRole` annotation and its branch of
  `PermissionAspect`, `AuthenticatedUser.hasRole` and `hasAnyRole`, and `SecurityContextHolder.hasRole`. Entries are
  authorized by the dispatcher, from the permission IDs their descriptor declares.
- platform-auth's annotation-based authorization, which nothing used either: `@RequirePermission`, `@Anonymous` and
  `PermissionAspect`, with platform-auth-servlet's `AuthorizationExceptionAdvice` and the two beans that registered
  them. The aspect was the last code that honoured `platform:bypass`, which super-admin forbids (not seeded, issued or
  checked). platform-auth no longer depends on `spring-boot-starter-aspectj`.
- The codes of `PlatformPermissions` outside the catalog: `BYPASS_PERMISSION_CHECK`, `TENANT_MANAGE`, `TENANT_VIEW`,
  `ADMIN_MANAGE`, `AUDIT_VIEW`, `SYSTEM_CONFIG`, `LICENSE_READ`, `DATA_RECOVERY`, `BOOTSTRAP_READ` and
  `BOOTSTRAP_CREATE_FIRST_ADMIN`. Their IDs are retired and never reused. `PlatformPermissions` keeps
  `BOOTSTRAP_ROLE` and `defaultPermissionsFor`, which gives a bootstrap role nothing: a bootstrap session gets its
  permissions from the identity owner when it is opened.
- The Architecture Guard's `JavaStaticBoundaryExecutor`, with `BrixArchitectureRules.javaStaticBoundaryExecutor()`,
  `JavaStaticBoundaryRequirement`, `JavaStaticBoundaryRuleResult` and `JavaStaticBoundaryViolationException`: a second
  table of rules by `moduleKind` that no module ran. Its three plugin-api rules (no infrastructure adapter, no runtime
  implementation, no Spring container) are in the plugin profile, which a module runs from its `ArchitectureTest`.
  The guard no longer depends on architecture-governance.
- architecture-governance's `ModuleKind.isJavaStaticBoundaryTarget()` and the `java-static-boundary` executor that its
  execution plans listed: no executor by that name exists since the guard's `JavaStaticBoundaryExecutor` went. A plan
  holds the artifact graph and the executors of the module's descriptors; the guard profile a module runs is chosen
  by its own `ArchitectureTest`.
- `DataOwnershipRule.noRawPersistenceApiInCoreOrDomain()`, which nothing ran either: it refused in core and domain
  packages the Jakarta Persistence mappings and Spring Data repositories root DATA-024 lets a plugin core use. The
  plugin profile's persistence rules judge them.
- **The release of a login lock, and identity tokens without a version** (standard-link plan point 45c-1, D287; see
  Fixed). They were public and are removed without a deprecation, under exemption EX-2026-022: this SDK has never been
  released.
  - `IdentityAccountCapability.unlockExpiredLoginLock(Long, Instant)`: a lock after failed logins is no longer a status
    of the identity, so there is nothing to release.
  - The constructors `JwtIssuerCapability.IdentityTokenRequest(Long, String, String)` and
    `(Long, String, String, String)`: name the identity's own token version after the user name,
    `IdentityRecord.tokenVersion()`.
  - The setting `platform.security.jwt.token-version`, which gave every identity token the same version, with
    `JwtProperties.getTokenVersion()` and `setTokenVersion(int)`. A host that still sets it can drop it; it has no
    effect.
- **Recording a platform login without deciding it** (standard-link plan point 45c-3, D288; see Fixed), without a
  deprecation as well, under the same exemption.
  - `IdentityAccountCapability.recordFailedLogin(Long, int, int, String)` and `LoginFailureRecord`:
    `decidePlatformLogin(Long, boolean, int, int, String)`, which is new, takes whether the password was right, counts
    it if it was wrong and says what to answer, `PASSED`, `FAILED` or `LOCKED`.
  - `IdentityAccountCapability.recordSuccessfulLogin(Long, String)`: `completePlatformLogin(Long, String, int, int,
    String)`, which is new, checks the code of the second step, uses it up and decides the attempt the same way;
    `PASSED` clears the count of failures and records the login, and `UNAVAILABLE` says that the host cannot check
    codes. `verifyTotp` stays for the logins that count for themselves.
  - The constructor `AuthFlowCapability.MfaVerifyCommand(String, String)`: the command names the caller's address as its
    third component, as `LoginCommand` does; it may be `null`.
- **Checking a code without its time step** (standard-link plan point 45c-4, D289; see Fixed), without a deprecation as
  well, under the same exemption. `TotpCapability.validateCode(String, String)`: `matchTimeStep(String, String)` checks
  the code and returns the time step it belongs to, which whoever accepts the code records, so that it works once. An
  implementation of the interface has to provide it now; it was a default method that took every code for wrong.
- **An endpoint invocation's full constructor without the caller's address** (standard-link plan point 45c-5, D290; see
  Fixed), under the same exemption. `EndpointInvocation` has a 16th component, `callerAddress()`; only the runtime
  builds one with all of them. The shorter constructors, which tests use, stay.

### 🐛 Fixed

- **An invitation is accepted on its own page only** (identity-auth BRX-IA-ONBOARD-002). The page of an invitation and the
  login page of the same browser shared one place on the server, so that one of them could go on with what the other had
  begun. Each has its own now, and with two invitations open each page accepts the one that it shows, or asks for its
  link again.
  - The page of an invitation uses `GET /auth/api/invitation`, `POST /auth/api/invitation/password` and
    `POST /auth/api/invitation/totp`; `/auth/api/password` and `/auth/api/totp` are for a login alone, and
    `/auth/api/state` no longer speaks of an invitation. The tries and their limits are as before.
  - Whoever has accepted an invitation lands on the home page of the console, in the tenant that they have joined. It was
    the page that another tab of the browser was signing in for, if there was one.
  - To do in a host: nothing. A page of an invitation that is open during the upgrade, and one that an older host behind
    the same address answers, cannot be finished: open the link in the mail again once every host is new.
- **The MUI adapter is type-checked again** (frontend BRX-FE-UI-001). `infra-adapter-ui-mui` had 22 type errors and was
  left out of `pnpm run typecheck`. Behind some of them were faults of the components: `Tabs` broke when extra content
  was given for the left side only, an inline `Form` had gaps of 128 pixels instead of 16, and a `ListItem` that cannot
  be pressed did not show that it is selected or disabled. Props that `BrixUI` does not have are gone from `Drawer`, `Popover`, `Spin` and
  `Tabs`. No page of the platform uses this adapter yet.
- **Small things around the logins and the platform console** (identity-auth M1 slice 4, point 19).
  - The staff login refuses a mail address with a control character: `400 invalid_identifier`. PostgreSQL does not take
    one of them, so the login answered as if the database were down.
  - Each host sends at most two setup links for a recovery code at a time; whoever asks meanwhile gets
    `503 temporarily_unavailable`, as when the mail server is down, and asks again in a moment. Each request keeps a
    database connection until the mail server has answered, and there was no limit to how many did.
  - People are looked up by their mail address through an index, `idx_sys_identity_email_lower`, which
    platform-identity's migration V013 adds. While it is made, nothing can be written to `sys_identity`; when a change of
    that table stays uncommitted for 10 seconds, the host stops, and the next start runs the migration again.
  - The platform console says in words what has become of a request that failed, where it showed `HTTP 404`: with the
    error's code and, if the answer names it, the trace, or with what to do when the person can put it right. It no
    longer shows how many members a tenant has: the server never said so, and the page showed 0.
    `PlatformTenantDto.memberCount` of `@brix-sdk/platform-admin-web` is gone.
  - The login takes the place of the page that sent somebody to it. Back led to that page, which sent them to the login
    again. A host that hands `navigate` to `createBffSessionAuthState` decides itself.
  - To do in a host: nothing, but a test that watches `window.location.assign` for the way to the login has to watch
    `replace`. The lines that the enterprise host logs while it works on a call begin with the call's trace now (Spring
    Boot's `logging.pattern.correlation`), which is what the number on the page leads to. An address that no page has
    says so there; it showed an empty page.
- **After an invitation is revoked, the console lets somebody else be invited as a tenant's first owner.** Opened again,
  the window took the revoked invitation for one that waits: the address could not be changed, and what it offered, to
  send it again or to revoke it, the server refuses. A host has nothing to do.
- **A setup of staff credentials undoes nobody's change of the account** (identity-auth M1 slice 4, point 16b). The setup
  page of staff read the account before it had locked it, and wrote it back as it was: an account that was disabled at
  that moment could become active again, or one of the two ended with a deadlock. The setup and the sending of a setup
  link lock the account first and then its links, as the platform administrators' setup and the operators' guide do. A
  link goes to the address that is invited, also when the account that had it has just been given another one. To do in a
  host: nothing.
- **Plugins get the host's notifications.** `platform-notification` did not say of its `NotificationCapability` that it
  is a capability, so the host's registry did not have it: a plugin that declares it as optional was told that there is
  none, and one that requires it did not start. A host has nothing to do.
- **A tenant switch that meets a renewal keeps the login** (identity-auth BRX-IA-SESSION-001). A console that switches
  the tenant or signs out gives its refresh token back. When another request of the same browser had just renewed it,
  the authorization server took that for a stolen token and ended the whole login. Now it ends that one authorization
  only. A replaced refresh token that comes to be renewed still ends the login.
- **The root scripts `lint`, `typecheck`, `test` and `build` of pnpm come to an end** (standard-link plan §11.1, point
  45x-12). Five folders that once were repositories of their own (`infra-adapters`, `platform-commons`,
  `platform-devtools`, `runtime-sdk`, `shared-runtime`) ran the same script over "their" workspace, which is this one,
  themselves included, and so on until the memory was used up. Their scripts are gone: run the root's, or one package's
  with `pnpm --filter <package> run <script>`. The root's `lint` and `typecheck` check what CI checks, and a package
  that fails no longer hides the ones after it. `build:all`, the same as `build`, and `dev`, which never got past its
  first package, are gone too. CI's Lint fails for a package whose script runs pnpm recursively.
- **platform-tenant answers an unknown tenant with `IllegalArgumentException`** (root BRX-RS-DATA-025, DATA-042).
  `suspendTenant`, `activateTenant` and `terminateTenant` threw Jakarta Persistence's `EntityNotFoundException`, an
  ORM exception type that plugin code does not use; they now throw `IllegalArgumentException("Tenant not found:
  <id>")`. No code calls them yet.
- **The frontend architecture lint reports what its rules mean** (standard-link plan queue item 19).
  - Red Line 8 refuses Node's `events` and `node:events` by their module names only. It used a pattern as well, which
    also refused a module's own `./events` file, where the plugin shared packages, platform-shared and
    runtime-sdk-api-web keep their event types.
  - The Page/Hook/Repository rule (`@brix-architecture/frontend-layer-boundary`) takes `HttpCapability` from the
    mobile contract, `@brix-sdk/runtime-sdk-api-mobile`, as it does from the web one: a mobile Repository that called
    the capability was reported as calling HTTP without one.
  - `@brix-sdk/eslint-config-architecture` has presets that work from a package's own directory: `configs.ui` for UI
    code of the same JavaScript permission domain (plugin packages and platform consoles) and `configs.platform` for
    every other frontend package. Each parses TypeScript with `@typescript-eslint/parser` 8, matches files relative to
    the package and reports an `eslint-disable` comment that disables nothing. The default export selected its BrixUI,
    design token, role literal, test id and accessibility blocks by repository paths, which never matched when a
    package linted its own directory, and set no parser. In `configs.ui` the BrixUI patterns are part of every
    layer's `no-restricted-imports`, where a separate block used to replace the layer patterns. The package's peer
    range for ESLint is now `^8.57.0 || ^9.0.0`; the presets are tested on both.
  - platform-admin-web and platform-tenant-web use `configs.ui`. In platform-admin-web the test id rule now reaches
    `src/` and four action buttons get a `data-testid`.
  - `configs.contract`, for the Layer 2A contracts: contract layer purity in `src/types/**`, which the default export
    selected by the path `**/runtime-sdk-api-web/src/types/**`, and React for types only. runtime-sdk-api-web and
    runtime-sdk-api-mobile lint with it; before, they had no lint at all, and nothing stopped a value import of React,
    which type-checks and makes the published contract need React at run time.
  - Every package with TypeScript sources lints with a preset: the platform consoles with `configs.ui`, the two
    contracts with `configs.contract` and the other 35 with `configs.platform`, among them the two UI adapters that
    the Lint job had skipped since 2026-05. Their lint scripts are `eslint src`; `--ext` is not an option of flat
    config. The Lint job fails a package that has TypeScript sources under `src/` but no lint script, or a lint script
    but no ESLint configuration; it used to list the second kind and go on. Eight eslint-disable comments named rules
    of plugins no configuration loads and one disabled nothing: they are gone. The deprecated role API's own
    implementation (`useAuth` in runtime-sdk-react) says why it still calls `hasRole`, until 4.0.0 removes it.
  - create-brix's governed UI template ships `eslint.config.js` with `configs.ui`, a `lint` script and the rule
    package and ESLint as dev dependencies, and `test:phase7` lints the generated UI sources with the preset. The
    template's `routes.ts` held JSX, which neither ESLint nor `tsc` parses in a `.ts` file: it is `routes.tsx` now.
  - Red Line 1 refuses the infrastructure adapters by the scope they are published under, `@brix-sdk/infra-adapter-*`.
    It named the old `@brix/` scope and matched no real import. `configs.ui` and the default export carry it;
    `configs.platform`, which a runtime profile that assembles the adapters uses, does not.
- **CI runs the architecture checks it skipped.** The Architecture Check workflow ran its checks as steps of one job,
  behind a Maven dependency analysis that could only fail on a fresh runner: it named one module without the modules it
  depends on, and it never compiled, so it had never analysed anything either. The governance and guard tests, the
  platform admin redline scan, the ESLint architecture rule tests, the lint and the type check behind it had not run on
  `main` since 2026-08-03. Each check is now a job of its own, so a failing check no longer hides the others, and the
  dependency analysis is gone. A failed Java test, ESLint rule test or redline finding is also written as a GitHub
  annotation, which can be read through the API without signing in.
  - Every push to `main` runs Architecture Check and Code Coverage, whatever it changes. Both used to run only for some
    file types, so a push of resources alone, such as a guard allow-list, a contract lock, a manifest or a migration,
    ran no architecture test. A later push no longer cancels an earlier push's run: each push has a result of its own.
  - The lint job lints the packages that have an ESLint configuration, today platform-admin-web and
    platform-tenant-web, and lists the 20 packages that have none: their `lint` stopped at "couldn't find a
    configuration file" before checking anything, and failed the job on every run. They get a configuration with the
    frontend architecture lint (queue item 19).
  - The type check builds the declarations platform-hosted-login-web imports before it runs: platform-design-tokens,
    then infra-adapter-ui-native and platform-i18n-web. It used to stop at that package with "cannot find module".
  - platform-admin-web's architecture test (no Page, Hook or Repository entry point; Pages reach Repositories only
    through Hooks; no network calls in Hooks and Pages) runs on every push as a job of its own. It ran only in the
    pull request coverage job, whose failures never failed the job.
  - The scaffold job runs create-brix's governed Phase 7 smoke (`test:phase7`): the plugin, operational module and UI
    templates generate no controller, scan, broker or JDBC client, fetch, UI vendor or placeholder, and ship their
    manifests and contract lock test. It used to run the command `create-brix app`, which only failed.
  - The "Runtime Shell v3.0.10 Phase 0 Guard" job is gone. It could not pass on a fresh runner: it built
    runtime-sdk-api without the modules it depends on, and one of its greps looked for a phrase the manifest schema
    never contained. runtime-sdk-api's tests run in Code Coverage with the whole build; the v3.0.10 root is superseded.
  - The 13 workflow files under package directories (`packages/@brix/*/.github/workflows/`) are gone. GitHub runs
    only the workflows at the repository root, so none of them ran after the packages moved into this repository.
    Their build, test, lint and dependency cycle checks run in the root workflows, and their release and API
    documentation jobs are not how Brix is published. The governance registry names the root Architecture Check as
    the CI evidence for the guard self-tests.
- **A body that is not JSON text is an invalid request, not a server error.** The host used to fail on it before the
  dispatcher, for any caller: the enterprise host answered 500 `PLATFORM-S-001` and logged an error with a stack. A
  call that passes the access checks now gets 400 `endpoint.invalid_request` with one violation, path `$` and rule
  `json`; a call without a verified caller gets 401, one the entry refuses 403.
- **An endpoint reads the numbers the client wrote.** The runtime read a request body with the host's JSON
  mapper, which rounds a decimal to the nearest `double`: an amount of `12345678901234567.89` reached the handler as
  `12345678901234568`, an `integer` property took `2.0000000000000001` for 2, and two requests that differed past the
  17th digit had one idempotency fingerprint, so the second got the first one's answer. An endpoint now reads the
  body's text with every decimal digit (root BRX-RS-MANIFEST-022): its schema check, its fingerprint and its `I` see
  the number sent, and a repeated call gets every digit of the first answer. A number whose exponent would make it
  longer, written out, than the host's parser takes one (1000 digits by default) is refused with
  `endpoint.invalid_request`, rule `type`, before anything works on it.
- **An endpoint handler that answers after its deadline no longer commits.** A handler that did its work synchronously
  and returned after the deadline was committed and answered with success. The runtime now checks the deadline once
  more before the commit: the work rolls back, the cancellation signal is set and the call answers 504
  `endpoint.deadline_exceeded` (root BRX-RS-DATA-011, DATA-028).
  An operational module's endpoint answers 504 too; its owners commit their writes themselves, so a repeat with the
  same `Idempotency-Key` gets the kept result.
- **What `CommandCapability` promises.** Its documentation said a command is delivered exactly once per idempotency
  key, and that the provider reports the outcome through its own events. Brix promises at-least-once delivery
  (root BRX-RS-MESSAGE-020); the provider applies a command at most once per key of the sender and tenant, and the
  sender reads the outcome with `CommandClient.status(commandId)`.
- **The Architecture Guard checks the plugins and platform modules that exist.** Several rules named package roots
  that no code uses, or only one of the plugin roots, and passed without checking anything:
  - The commons profile looked for `io.brix.commons`; platform-commons is `io.brix.platform`. It now checks that
    root, and a module that runs it without a class under the root fails instead of passing.
  - The plugin rules knew only `io.brix.app`, where `create-brix phase7 plugin` puts a plugin. They now also cover
    `io.brix.enterprise.app` and `io.brix.samples`, from one definition, `ArchitectureLayers.PLUGIN_ROOTS`.
  - The rule against using another plugin never fired: besides the roots, `noClasses()` inverted the violations
    its own condition reported. A plugin may use another plugin's `api` package and nothing else of it.
  - The sample plugins run the plugin profile.
  - `ConfigViaCapabilityRule.noSystemEnvAccess` never fired: `noClasses()` inverted the calls its condition
    reported. It now refuses `System.getenv()` and `System.getProperty()` in every plugin and host that runs the
    plugin or host profile.
  - Six platform classes already use Redis directly. They are listed in
    `META-INF/brix/guard/platform-redis-clients.txt` of their modules under exemption EX-2026-004, and the lists
    only shrink.
  - The operational profile looked only at packages named `operational` and passed when there were none, and no
    module ran it: platform-admin's handlers and request types went unchecked. It now checks every class of the
    module and fails on a module with none. It also refuses the runtime's implementation outside the operational SPI,
    and any platform class outside the module other than a Data Owner's internal contracts and published api (root
    BRX-RS-LAYER-015, LAYER-016). platform-admin and platform-auth-operational run it.
  - The platform plugins run the plugin profile, by their `moduleKind`, and the commons profile: platform-audit's
    three artifacts first. The plugin rules do not count a platform plugin as a plugin, so a test keeps platform-audit
    off other platform plugins' implementations, as identity's and tenant's do.
  - platform-identity, platform-tenant and platform-tenant-api run the plugin profile and the commons profile too.
    Their Spring auto-configuration still reads five settings with `@Value`; those five members are listed in
    `META-INF/brix/guard/spring-value-readers.txt` of the two modules under exemption EX-2026-009, and any other
    `@Value` fails.
  - platform-auth runs the plugin profile next to the commons profile (its one `@Value` member is listed under the
    same exemption) and a boundary test like the others'; platform-auth-api runs both profiles, and
    platform-notification, which has no plugin manifest, the commons profile. Every platform module now runs the
    profile of its `moduleKind`.
  - The plugin profile's `@EventListener` rule passes a module without methods, such as an api of constants: it used
    to fail it as "no classes checked". The rules about classes still fail a module without classes.
  - The plugin profile's security rules (JWT libraries, Auth0, Spring Security crypto, the Spring OAuth2 client) looked
    only at packages named `core` and passed when there were none: in a plugin of one artifact, such as
    platform-identity, and in most enterprise plugin cores they checked next to nothing. They now check every class of
    the module and fail on a module with none (root S-1, BRX-RS-MANIFEST-009). platform-auth's three classes that use
    these libraries are listed in `META-INF/brix/guard/jwt-library-users.txt` and `spring-crypto-users.txt` of its test
    resources under exemption EX-2026-010; a list lets a class through its own rule only, and the lists only shrink.
  - The plugin profile's messaging rules (`KafkaTemplate`, `RabbitTemplate`, `KafkaProducer`, `StreamBridge`,
    `JmsTemplate`, broker SDKs, the outbox implementation), the rule against the runtime's implementation and the rule
    against another data owner's repository likewise check every class of the module now, not only packages named
    `core` (the repository rule also `service` and `app`). `NoContainerAssemblyRule` replaces
    `NoRestControllerInCoreRule` (see Removed): a `@RestController` or `@Controller` is refused anywhere in plugin code
    (root BRX-RS-MANIFEST-016, MANIFEST-021). Only the rules about a plugin's own layers still look at packages by
    name, and a test of the guard names them: any other rule that checks nothing in a module without those packages
    fails it.
  - The OkHttp rule of the plugin and host profiles named OkHttp's Maven group, `com.squareup.okhttp3`, and never fired;
    it names the package, `okhttp3`. The JWT rule also refuses Nimbus, jose4j and Spring Security's JWT and
    resource-server support, and the broker rule Spring JMS, its listeners included. A test uses every library rule's
    library by its real class names, so a rule that names a package the library does not have fails it.
  - The plugin profile refuses the infrastructure SDKs it did not name (root P-3, A-1): object stores and cloud vendors'
    SDKs, JDBC drivers and connection pools, Redisson, and the other HTTP clients, with the JDK's URL connections,
    opened URLs, sockets and channels (`NoInfrastructureSdkRule`, `NoDirectHttpClientsRule.noOtherHttpClients`). No plugin
    module of either repository used them.
- **Event and command handlers no longer commit after their deadline** (root BRX-RS-DATA-011, DATA-028). The
  deadline applied only to a handler that returned an unfinished stage. A handler that did its work before it
  returned, as handlers do, ran past the deadline and still committed. Now:
  - the handler's unit of work lasts no longer than the time left before the delivery's deadline (half the relay
    lease), so its statements stop, and its waits for a pooled connection end, at the deadline;
  - a handler that returns after the deadline fails the delivery before the commit, so its writes, the inbox
    receipt and a command's business key roll back, and the message is retried.
- **The documented ordering guarantee names its exception.** A parked message, in the publisher's outbox or at a
  subscription, holds nothing back: the later messages of its key go on, and a replayed one arrives after them. The
  events guide also lists the identifiers that cannot change once a plugin runs in production (`pluginId`,
  `storageId`, event and command types, handler ids, published schema versions and task ids), with what a change
  does and what to do instead.
- **Hosts no longer keep parked payloads in memory.** Every host read every parked record into its heap, so a burst of
  parked events could fill the heap of all hosts at once, and again after each restart. Now:
  - a host keeps what it lists and where each record is in Kafka, whatever the size of the payload;
  - a replay or a discard reads the record back. When Kafka does not give it back, a replay answers `503` with
    `EVENT_PARKED_UNREADABLE` and the event stays parked;
  - `/actuator/events` also shows each event's `producerPluginId` and `tenantId`, and a sender asking after its parked
    command is answered from them, without reading Kafka;
  - a host that has not read the parking topics yet says so: `/actuator/events`, a replay and a discard answer `503`
    until it has, so an empty list always means that nothing is parked.
- **Only the owner is waited for.** A failure counted as "owner unavailable" whenever a connection failure appeared
  anywhere in its chain, so a service a handler calls could hold a partition back for good, spending no attempt. That is
  now a failed attempt. A delivery waits only when the plugin has not started, or when the persistence layer says that the
  database cannot be reached. Another store failing with a Spring data access exception no longer reads as the database.
- **A wait has a limit.** A message the receiving side cannot take no longer waits for ever, at a fixed pace:
  - the pauses between its tries double, with jitter, up to a minute;
  - after `brix.outbox.relay.max-wait` (24 hours by default) it is parked with the code it waited for, and the later
    messages of its key go on. This holds for the relay and for a subscription's consumer;
  - the host does not start when the limit is not below the retention of the event topics;
  - while Kafka cannot be reached at all, the relay still pauses without trying anything, and that time counts against
    no wait.
- **The relay knows why Kafka did not take a message.** `KafkaTemplate` wraps what the producer reports, or throws it
  from `send()`, so the Kafka transport recognized no real failure: each one spent an attempt, and brokers that refused
  writes had the messages parked after about three minutes. Now:
  - a record Kafka can never take, such as one too large or one whose topic name the brokers refuse, is parked at once;
  - brokers that cannot take writes now (too few replicas, no leader, a send that timed out, a topic that cannot be
    prepared) or that refuse the host (an ACL, its identity) are no fault of the message: it waits without spending an
    attempt and leaves by itself once the cause is gone;
  - while a type waits, the relay tries one of its messages every few seconds and sends the other types;
  - a wait parks nothing, so it is counted in `brix_outbox_waits_total{outbox,type,code}`.
- **Sending a notification has a time limit** (root BRX-RS-RESILIENCE-001). JavaMail waits for ever on each step
  unless told otherwise, and the SMTP adapter told it nothing: a mail server that took the connection and never
  answered held the caller's request thread, its transaction and its locks, and every mail health check, for good.
  Now:
  - each connect, read and write has a timeout: `brix.infra.email.smtp.connect-timeout`, `read-timeout` and
    `write-timeout`, 5, 10 and 10 seconds unless the host sets others. They are set on the mail sender, so the mail
    health check's connections are bounded too;
  - a whole delivery ends at the deadline of the call it runs in, or after `brix.infra.email.smtp.send-timeout`
    (30 seconds) outside one. Then the adapter closes the connection: the server never accepts a message whose end it
    has not acknowledged, and the delivery fails as a timeout, so the caller's write rolls back with no email sent.
    Once the deadline has passed, it does not connect;
  - a failure while saying goodbye after the server accepted the message no longer fails the delivery;
  - the adapter refuses to start when `spring.mail.properties` sets any of these timeouts, a socket factory, its
    fallback or a proxy itself, when the mail sender is not a `JavaMailSenderImpl` with a host, when its protocol is
    neither `smtp` nor `smtps`, or when one of the four limits is not positive;
  - a failed delivery is logged once at WARN as `event=notification.delivery_failed`, with the outcome, the template,
    the masked recipient, the trace id and a safe detail such as the reply code; never the address, a link or the
    server's reply text. The caller still gets `notification.delivery.failed`;
  - meter `brix.notification.sends{template,outcome}`, outcome `sent`, `rejected`, `timeout` or `failed`. The
    platform's four templates start at zero, so the first failure after a start shows as an increase.
- **The FIRST_OWNER invitation flows no longer deadlock** (multi-tenant §5.7; standard-link plan queue item 43, D274).
  An acceptance, and the delivery that sends the link after the invitee's setup, locked the invitation and then its
  tenant; a resend and a creation locked the tenant first. When two of them met on one tenant, each held what the other
  needed: PostgreSQL ended one of them after a second, and its caller was answered 409 `persistence.lock_timeout`. Every
  flow now locks the invitation, the tenant and the installation quota in this order, so the second waits for the first
  and is answered by what it left: a resend that comes after the acceptance, for example, gets 409
  `platform-tenant.tenant_not_pending_activation`. Two decisions that were made from a row read without its lock are
  fixed with it:
  - a revocation that met the acceptance could write `REVOKED` over `ACCEPTED`, on a tenant that was already active. It
    now waits and is answered 409 `platform-tenant.first_owner_invitation_not_revokable`;
  - two calls of `suspendTenant` or `terminateTenant` for one tenant at the same moment could both release its slot in
    the installation quota. The second now waits and finds the tenant's new status. No code calls them yet.
- **Callers no longer wait for each other's connections** (root BRX-RS-MESSAGE-008; query design §5.8; standard-link
  plan queue item 43, D275). A unit of work keeps its pooled connection while it calls another owner, whose unit of work
  needs one of its own. With more such callers than connections, those that came first took every connection and then
  waited for each other's until a deadline ended it, and the query's circuit breaker refused most of the rest: on a host
  with 20 connections, 30 callers got 147 answers and 3,484 refusals in 12 seconds. Now new work gets a connection only
  while enough are left for what may start inside work that has begun, so what has begun finishes and everybody is
  answered. See [Queries](../guides/queries.md#host-settings).
  - The host works out how many to leave from its plugins' manifests: one for another owner's write, one for each query
    of the longest chain (at least one), one for an audit record. There is nothing to set. New work has that many fewer:
    17 of 20 where no plugin sends a query. Add them to the pool's size if requests need all of it.
  - A wait for a connection ends and fails as before, at the deadline or after the pool's own timeout.
  - Gauge `brix.persistence.connections.waiting`: the threads that wait before they ask the pool, which
    `hikaricp.connections.pending` does not count.
  - `event=connection_pool.checked` and `event=connection_pool.too_small` say `queryChain` and `keptForNestedWork`
    instead of `queryDepth`. The minimum counts a request and the connections kept for what starts inside it, not
    `brix.query.max-depth`, so it can be higher or lower than the one logged before.
  - A unit of work that is nested deeper than connections are kept for is logged once, at WARN, as
    `event=connection_pool.nesting_not_covered` with its transaction's name.
- **Relays and clean-ups of two hosts no longer deadlock** (root BRX-RS-MESSAGE-027; standard-link plan queue item 43,
  D277). Every host's relay claims messages from the same outboxes, and every host deletes old rows from them, from the
  inboxes and from the tables of idempotency keys and command outcomes. They chose rows first and locked them
  afterwards, so two hosts at work at the same moment could lock the same rows in opposite orders. PostgreSQL then ended
  one of the two, and that host's round or clean-up failed and was tried again. Now they leave out the rows another
  transaction has locked (`FOR UPDATE SKIP LOCKED`), so none of them waits:
  - a relay leaves the messages another relay is claiming to that one, and takes the next ones. The messages of one key
    still leave in order;
  - a clean-up leaves rows that somebody else has locked to the other host, or to its next pass;
  - a host that runs alone works as before.
- **PostgreSQL notices when a host is lost** (standard-link plan queue item 43, D278). A host that loses its network or
  its power closes nothing, and PostgreSQL kept its transactions open, with every row they had locked, until TCP gave
  the connections up: more than two hours with the defaults of Linux. The relays, deliveries and requests of the other
  hosts that needed one of those rows waited for it and failed, again and again. Now each new connection of a host's
  pool asks PostgreSQL to probe it when it has been quiet for 10 seconds, to end it when three probes in 15 seconds stay
  unanswered, and to end one on which something sent has not been taken for 25 seconds. The rows are free after
  about half a minute. See [A Host That Is Lost](../guides/deployment.md#a-host-that-is-lost).
  - A slow host keeps its connections: its kernel answers the probes, however long a statement, a transaction or a
    migration takes. Only a host that stops reading an answer for 25 seconds loses the connection it comes on.
  - There is nothing to set. `spring.datasource.hikari.connection-init-sql` runs after these settings and can change
    them. They are sent only to a `jdbc:postgresql:` URL and need PostgreSQL 12 or later.
  - A pool that somebody started before the host could complete its settings is left as it is and logged once at WARN as
    `event=connection_pool.lost_host_not_detected`.
- **A handler that waits for its own command's receipt fails at once** (root BRX-RS-MESSAGE-012; standard-link plan
  queue item 43, D279). `CommandSubmission.durableReceipt()` completes after the commit, and the commit comes after the
  handler. A handler that waited for the receipt, or whose result was made from it, waited for itself until its
  deadline, or without end in `join()`, and kept its connection and every row it had locked. PostgreSQL cannot see such
  a wait. Now it fails at once with an `IllegalStateException` that says so, the unit of work rolls back and the command
  is not sent. Code that ignores the receipt, as the samples do, that attaches to it, or that waits for it once the unit
  of work has ended works as before. See [Commands](../guides/events-and-commands.md#commands).
  - A handler that waited with a limit, caught the `TimeoutException` and went on now fails, unless it catches every
    exception: then it goes on at once, and its command is sent as before. Leave the wait out: it could never succeed.
  - The receipt is recognized, and so are the stages made with its own methods other than `minimalCompletionStage()`; a
    future that only contains it, such as one of `CompletableFuture.allOf`, is not.
  - The guides now say how to keep units of work from deadlocking: [Row locks](../guides/backend-development.md#row-locks),
    one altered table per [migration](../guides/backend-development.md#migrations), and
    [one owner deep, one way](../guides/queries.md#host-settings).

- **A lock after failed logins holds only at the login where they failed** (root BRX-RS-SECURITY-014, identity-auth
  BRX-IA-ABUSE-001; standard-link plan point 45c-1, D287). Too many wrong passwords at the platform console's own login
  set the status of the whole identity to `LOCKED` and raised its token version. The hosted login then refused every
  code of the second factor, also once the lock had run out, until somebody tried the platform console's login again,
  which staff have no reason to do; and the identity could not be invited as a first owner. Now the lock belongs to the
  platform console's login alone, for both of its steps: the status and the token version stay, so the other logins and
  the sessions that are open go on. Once it has run out, the count of failures starts anew; a completed setup ends it
  too, because the failures were about the old credentials.
  - Identity tokens carry the version of the identity they are for. They all carried version 2, so that an identity
    whose version had risen above it, by a new password or a lock, could not accept an invitation any more: every
    attempt answered 401.
  - An identity that an earlier version locked as a whole is active again, and only its platform login stays locked,
    until that lock runs out: `platform-identity`'s V008 writes it so (point 45x-13). V008 first waits for the changes
    of identities that are under way, for at most 10 seconds; otherwise it changes nothing, the host does not start, and
    it runs again at the next start. Where a host does not run migrations itself, run V008 before the host starts.
  - Before the upgrade, look at `SELECT id, email, locked_until FROM sys_identity WHERE status = 'LOCKED'`. V008 makes
    those with an end (`locked_until`) active, as the version before read them. If an operator locked one of them on
    purpose, empty its `locked_until`: an identity that is `LOCKED` without an end stays as it is.
  - From then on the status `LOCKED` closes every login until an operator writes another one; nothing but an operator's
    own SQL writes it. To end the sessions that are open, too, raise `token_version` by one. An operator who closes an
    account for good writes the status `DISABLED`, and raises `token_version` as well. The columns of the older lock,
    `failed_login_count` and `locked_until`, are gone after V014: leave them out of such a statement.
  - A host built before this change must not run beside one of this version: it locks the whole identity as before, and
    nothing here releases it.
  - The audit action `IDENTITY_LOCKED` keeps its name and now says that the platform console's login was locked; in the
    records of earlier versions the whole identity was.

- **A wrong code counts as a failed platform login, and attempts sent together get no more tries** (root
  BRX-RS-SECURITY-014, BRX-RS-DATA-030, identity-auth BRX-IA-ABUSE-001; standard-link plan point 45c-3, D288). The
  platform console's own login has two steps, the password and the code of the authenticator app, and five failures lock
  it for 15 minutes (`brix.platform.auth.lockout`). Wrong codes did not count, and the right password cleared the count,
  so whoever knew an administrator's password could try codes without an end. Now both steps share one count, and only a
  login that gets through both of them clears it.
  - Attempts of one identity are decided one after the other. Each used to ask for the lock before its password was
    checked and to count after that, so all that arrived together were tried, and failures at the same moment counted as
    one. What comes after the lock is now answered 423 `AUTH_ACCOUNT_LOCKED`, whether its password or code was right or
    not, and a code is not used up by it.
  - Counting a failure or recording a login no longer undoes what another request changes in the identity meanwhile, a
    password, a token version or the last code used: both wrote back the whole row as they had read it.
  - The right password of somebody who is no active platform administrator counts as a failed login there. The answer is
    401 `AUTH_INVALID_CREDENTIALS` as before.
  - The second step logs what it refuses, and the address of the last login (`last_login_ip`) is the one it came from;
    the second step used to empty it.
  - A host without `TotpCapability` or `SecretEncryptionCapability` answers the second step 503
    `AUTH_CAPABILITY_UNAVAILABLE` and logs which of them is missing. It used to call every code wrong.
  - A host of an earlier version that still runs beside one of this version does neither, and the right password there
    clears the count: all this holds once the last such host has stopped.
- **Of several requests with one setup link, one finishes the setup** (super-admin BRX-SA-SETUP-003, root
  BRX-RS-DATA-030; standard-link plan point 45c-4, D289). The first platform administrator sets a password and an
  authenticator app through a link that works once. Two requests that finished the setup at the same moment were both
  told that they had, and the password of the later one stayed. One that started the enrollment again while another
  finished the setup wrote the identity back as it had read it, pending and without a password: the link was used up and
  Bootstrap closed by then, so nobody could sign in to the platform any more, and no endpoint could mend it. Requests
  with one link now wait for each other, and those after the one that finished the setup change nothing.
  - `POST /api/platform/auth/setup/totp/init` answers them, and a request whose link is missing, wrong or has run out,
    400 with the new code `platform-admin.setup_link_invalid`. It answered 500 `platform.unknown`, with the failure's
    stack in the log.
  - The code that finished the setup does not sign in afterwards as well (RFC 6238 §5.2).
  - A host of an earlier version that still runs beside one of this version does not wait: set the first administrator
    up once the last such host has stopped.
- **Behind a proxy, the host tells its callers apart, and nobody chooses the address they are counted and recorded
  under** (root BRX-RS-SECURITY-001, SECURITY-011, SECURITY-014; standard-link plan point 45c-5, D290). The host took
  the address that connected, which behind a proxy is the proxy's for everybody: anyone could lock an account out of the
  hosted login for everybody with five wrong passwords, or use up the request limit of all. The platform console's login
  and the call log took the first address of `X-Forwarded-For` instead, which the caller writes itself. Now every part
  of the host goes by one address, the one that connected, unless `brix.runtime-shell.trusted-proxies`, which is new,
  names it: then the last address in `X-Forwarded-For` that is none of these proxies. See
  [Behind a Proxy](../guides/deployment.md#behind-a-proxy).
  - **A host behind a proxy has to name it.** Until then the login record (`last_login_ip`) and the audits show the
    proxy's address, and the host logs `event=request.forwarded_for_ignored` once.
  - A host that sets `server.forward-headers-strategy` to `native` or `framework`, or `server.tomcat.remoteip.*-header`,
    does not start. On Kubernetes, where Spring Boot turns the first one on by itself, the host takes it back: name the
    ingress controller's addresses with the upgrade, or all callers count as one.
  - `EndpointInvocation.callerAddress()` gives a handler that address.
  - Over IPv6 the host's limits count the /64 network of that address, not the address: a single line has 2^64 of them.
    Logs and records keep the whole address.
  - The token requests of the tenant console's own sessions no longer count for the limit. They all came from the host
    itself, so past 300 a minute sessions could not be renewed.
  - A session ends only when the authorization server refuses its refresh token. Any failure of a renewal used to end
    it, so a slow database signed out everybody whose token ran out just then. Now the session goes on with its token
    while that lasts; after that its calls answer 503 `BFF_RENEWAL_UNAVAILABLE` with `Retry-After`, and `/bff/session`
    503, until the renewal works again. The token endpoint does not carry out a renewal that it could not answer within
    8 seconds: the session asks again with the same refresh token, which would be used up and count as stolen.
  - The host renews 8 sessions per processor at a time and 32 at most, where it was 64: when everybody comes back at
    once, a host with little processor time had none of 64 ready in time. A renewal takes less than half of the
    processor time, too: the host no longer computes a BCrypt hash of
    `brix.identity-provider.tenant-console.client-secret` for each one. That secret may be longer than 72 bytes now;
    nobody could sign in with a longer one.
  - At most half of the host's request threads wait for an answer of the host itself at a time. When many staff came
    back at once, all threads could wait for renewals that no thread was left to carry out.
  - A logout revokes the refresh token also when `brix.identity-provider.tenant-console.client-secret` has a `+` or a
    `%`, which the BFF did not encode there as RFC 6749 §2.3.1 says (`event=identity.bff.revoke_failed`).
- **Nobody gets more tries at the hosted login than its limits say** (root BRX-RS-SECURITY-014, identity-auth
  BRX-IA-ABUSE-001; standard-link plan point 45c-6, D291). The host looked whether an account's failures had reached the
  limit, judged the password or the code, and then counted it if it was wrong: of many attempts sent together, all were
  past the look before the first one counted. An attempt takes its place first now, and gives it back when it was right
  or when the host could not judge it. The codes on the account setup page count the same way.
  - Wrong codes count for the account as well, wherever they come from: 10 within 15 minutes, unless
    `brix.identity-provider.login.max-code-failures-per-identity`, which is new, says otherwise. Whoever knew a password
    got five more codes to try from every further address.
  - A host whose `brix.identity-provider.login.throttle-window` is shorter than a minute does not start. A number without
    a unit means milliseconds, and such a window limited nothing.
- **Callers who have not signed in take none of a host's memory** (root BRX-RS-SECURITY-001; standard-link plan point
  45c-7, D292). Every login that somebody began opened a session, with a copy of the whole authorization request in it,
  and the host kept any number of them for 30 minutes, so that a few dozen callers could stop it. A session now begins
  with the right password, or with the link of an invitation or an account setup. What a login needs before that, its
  browser keeps in cookies that only this host gets: the query of the authorization request, 2 KB at most, the
  identifier, and the CSRF token, which the page still gets in an answer and sends back as `X-CSRF-TOKEN`. The page does
  not change. When somebody changes the account on it, they go on without a reload, which the host refused before.
  - Within 15 minutes the password of one account begins at most 20 logins (`event=identity.login.logins_exhausted`), and
    one link opens at most 20 times, wherever the callers come from: neither needs a code yet, and whoever begins a
    session can keep it.
- **The address in an audit record is never looked up as a name.** `RequestMetadataMasking.maskAddress` took
  `999.1.1.1` for an address, which the JDK asks the DNS server for, so whoever sent such an `X-Forwarded-For` made the
  audited call wait for that server. It now takes strict addresses only.
- **Publishing an event that may be lost waits for nobody** (root BRX-RS-RESILIENCE-001, MESSAGE-019; standard-link
  plan queue item 52, point 52a, D388). The call that published a BEST_EFFORT event sent it itself, after its commit
  and with its database connection still in hand, and waited for Kafka's answer. While the brokers did not answer, that
  took 30 seconds: 17 such calls held every connection the host has for new work, and other calls answered 503. The
  event now goes into a queue of the host's and the call ends. One thread hands the events to Kafka, in their order,
  and does not wait for an answer before the next one.
  - The host holds 1,000 of these events and 16 MB of them at most, until Kafka has answered. It drops what comes on top
    of that, what Kafka does not take, and what Kafka has not answered 5 seconds after the host began to stop. A unit of
    work that publishes thousands of them at once loses most of them, even while Kafka is well: publish fewer per unit of
    work, or declare the type `STANDARD`.
  - While Kafka can take none of a type, such as one whose topic is gone, the host drops the type's next events for as
    long as the last try took, and the other types go on.
  - BEST_EFFORT events with the same key keep their order only among those one host publishes.
  - New meters: `brix_event_best_effort_dropped_total{type,code}`, and `brix_event_best_effort_oldest_age_seconds`, how
    long the host has held its oldest one. The log names one dropped event per code every 10 seconds at most
    (`event=event.best_effort_dropped`).
  - The host no longer logs Spring Kafka's `Exception thrown when sending a message` for every record that fails. A
    message of an outbox that Kafka does not take is logged as `event=kafka.send_failed`, with its id and code instead of
    its content.
  - In automated tests on the in-process transport, a BEST_EFFORT event reaches its subscribers on the queue's thread:
    wait for it instead of expecting it when the call returns.
  - `QueuedBestEffortSender` takes the place of `TransportBestEffortSender`, and `OutboxTransport` has
    `publishAsync`, which publishes and waits unless the transport does better.
- **A call's deadline covers everything it writes** (root BRX-RS-RESILIENCE-001, DATA-011; super-admin
  BRX-SA-AUDIT-001; standard-link plan queue item 52, point 52b, D390). A unit of work that a call started in another
  module, through its internal contract, counted 30 seconds of its own, also when the call had one second left. And a call
  that had run out of time could still begin units of work, write commands and send BEST_EFFORT events: a task that was
  given up on and went on sent its commands a second time, beside the next run's.
  - A unit of work now gets no more time than the call it runs in has left, whichever module's it is. Once the time is
    up none begins and none that wrote commits (`persistence.timeout`), a command sent outside a unit of work is not
    written (`command.outbox_append_failed` with the reason `timeout`), and a BEST_EFFORT event published outside one is
    not sent: the new code `event.deadline_exceeded`, answered 504. The database counts whole seconds, so a statement
    may end up to two seconds late.
  - An audit record is a call of its own. It has two seconds from when its writing begins, whether the operation
    succeeded or failed, after the call's deadline and on a thread that was asked to stop before, and it takes the
    connections kept for work that has begun: the platform audit's records now do so too, which waited for a connection
    as any new work and were lost when the pool was exhausted. The runtime knows its own audit writers and the platform
    audit's `record`; a plugin cannot ask for it.
  - A command written outside any unit of work, and a command's status read there, run in a short transaction instead of
    going straight to the pool. A status that cannot be read there fails with the persistence code that says why, such
    as `persistence.unavailable` (503), where it was a Spring exception (500).
- **"Could not look" is no longer "there is no such row"** (root BRX-RS-RESILIENCE-005, DATA-042; review of 2026-12-25,
  finding 10; standard-link plan queue item 52, point 52c, D393). When a connection broke under a lookup by id, such as
  `findById`, the repository answered that the row does not exist: Hibernate swallows the failure when the transaction can
  only roll back, which PostgreSQL makes of it with any failing statement. Handlers believed it. Commands were rejected for
  good, and callers who had signed in were answered 401.
  - In a unit of work that can only roll back, a repository call that finds nothing, or answers with a list or not at all,
    fails: with `persistence.unavailable` when the connection is gone, so a delivery waits and spends no attempt, and
    otherwise with `persistence.failure`, such as after a duplicate key that the handler caught, or
    `persistence.timeout` once its time is up. A row that was found is still answered.
  - A call to `/api/*` whose token the host cannot check, since its database is out of reach or too slow, is answered 503
    `endpoint.authentication_unavailable` before any entry sees it, instead of 401 or 500.
- **A database that does not answer holds nobody for ever** (root BRX-RS-RESILIENCE-001; review of 2026-12-25, finding 5;
  standard-link plan queue item 52, point 52d, D393). When the database stood still, or the network swallowed what was sent,
  whoever waited for an answer waited for ever, and so did the relay: it stayed stopped after the network was back. See
  [Deployment](../guides/deployment.md#a-database-that-does-not-answer).
  - Whoever has waited 60 seconds for an answer fails with `persistence.unavailable`, and the connection is closed.
    Migrations have no such limit. A host does not start when the limit, the driver's `socketTimeout`, is less than twice
    `brix.persistence.transaction-timeout`: a host that set that to more than 30 s sets `socketTimeout` too.
  - When the database's machine or the way to it is gone, that takes 25 seconds, and a migration fails then too. The driver
    gets `tcpKeepAlive` and a `socketFactory` for that; a host that sets its own, for a cloud database, keeps it.
  - The pool gives an idle connection one second instead of five to show that it works, unless the host sets
    `spring.datasource.hikari.validation-timeout`. With five of them, a call with a deadline of 2 s came back after 25 s,
    and now does after about 5.
  - The driver waits 2 seconds instead of 10 for the answer to a request to cancel a statement.
  - The database cancels a statement of the relay, of a clean-up or of a task's claim after 30 seconds, for example one
    that waits for a locked table. A relay whose queue is too long to be counted in that time goes on sending.
- **A call that does not end in its time gives back what it holds** (root BRX-RS-RESILIENCE-001, LIFE-006; review of
  2026-12-25, finding 5; standard-link plan queue item 52, point 52e, D386 and D387). The deadline of an endpoint or a
  query ended only what looked at it. A handler that sat in a `join()`, behind a lock, in a long statement or before a
  database that had fallen silent kept its connection and the rows it had locked, and 17 of them held every connection the
  host has for new work. See [Deadlines and limits](../guides/endpoints.md#deadlines-and-limits).
  - At the deadline the call's cancellation signal is set, for the queries it makes too (it was set only once the handler
    had returned), and its thread is interrupted. Two seconds later its running statement is cancelled, for which the
    database has two seconds, and its connections are taken back: the rows are free, the pool opens new connections, and a
    handler that wakes later commits nothing.
  - From the deadline on the runtime says what the caller gets: 504 `endpoint.deadline_exceeded` when the handler took too
    long, and 503 `persistence.unavailable` when the database gave no connection or did not answer. It was also 504
    `persistence.timeout` when a statement was the first to notice the deadline.
  - A commit under way is not disturbed, and its answer counts after the deadline too. When none has come five seconds
    after the deadline the caller gets 503, and whether the call's writes were kept is not known.
  - What a request reads to check its token, before its endpoint runs, has five seconds in all; it waited for a connection
    for up to 30 seconds. When the database has just stopped answering, the pool tries its idle connections first, which
    takes a second more for each.
  - A mail server that does not answer the goodbye no longer keeps the call that sent the email waiting. The SMTP adapter
    says goodbye and closes the connection; set JavaMail's `quitwait` in `spring.mail.properties` to have it wait.
  - A thread that does not come back is logged with its stack (`event=call.thread_stuck`) and counted until it does. New
    meters `brix.call.taken_back` and `brix.call.threads.stuck`, both by `module`, `kind` and `entry`
    ([A Handler That Does Not Return](../guides/deployment.md#a-handler-that-does-not-return)).
- **A handler that does not come back costs one event, not the subscription** (root BRX-RS-MESSAGE-027, RESILIENCE-001;
  review of 2026-12-25, finding 5; standard-link plan queue item 52, point 52f, D386 and D387). A subscription's handler ran
  on the thread that reads from Kafka. One that never returned stopped the subscription on its host for good: nine events
  behind the first were never handled, and none was parked. See
  [A handler that does not come back](../guides/events-and-commands.md#a-handler-that-does-not-come-back).
  - Handlers of events and commands run on threads of their own, and the consumer keeps polling. Order is as it was.
  - At the deadline a handler is interrupted, and what it holds is taken back, as an endpoint's is. One that does not
    return is parked at once with `EVENT_HANDLER_STUCK` or `COMMAND_HANDLER_STUCK`, and the next event goes on. When that
    has happened four times the host leaves the subscription to the others; its health lists it under `left` and stays UP.
    Several that do not return together count as one time.
  - A delivery whose time ran out because the database gave no connection or did not answer spends no attempt. One whose
    handler took too long fails with `EVENT_HANDLER_TIMED_OUT` or `COMMAND_HANDLER_TIMED_OUT`; it was
    `EVENT_HANDLER_FAILED` or `COMMAND_HANDLER_FAILED`.
  - What cannot be parked, since Kafka does not take it, is offered again after five seconds, without calling the handler
    again. Only when the event goes to another host before that, or this one restarts, is the handler called again.
  - The position is committed once a second at most. So a subscription without an inbox may handle more events again after a
    crash: usually those of the last second, and up to 100 of a partition when an earlier one of it is not done yet, or when
    Kafka took no position meanwhile.
  - A task's run gives back what it holds in the same way, and the other tasks get a thread more while one does not return
    ([The deadline of a run](../guides/tasks.md#the-deadline-of-a-run)).
  - A host that stops while Kafka is gone waits five seconds for its producer; it was thirty. Whoever sent what the producer
    still has no longer waits for it, or sends it again.
  - New meter `brix.event.subscription.times.stuck`; `brix.event.subscription.lag` counts what is read and not finished
    too.
  - Adapter authors: `KafkaSubscriptionConsumer`'s loop is now `SubscriptionWindow` in `runtime-orchestrator`, which keeps
    what an adapter has read, delivers it and names the positions. `DeliveryDeadline.await` and
    `EventDeliveryException.whileHandling` take the code of a handler that took too long.
- **An event that fails holds back the later events of its key, and no others** (root BRX-RS-MESSAGE-027; standard-link
  plan queue item 52, point 52g, D395). A host took one event of a Kafka partition at a time. While it retried one, for
  almost three minutes, every event behind it in the partition waited, whatever its key. Now it reads on, and handles
  events of different keys at the same time; those of one key stay in order. See
  [What runs at the same time](../guides/events-and-commands.md#what-runs-at-the-same-time).
  - **Look at your handlers.** One handler object handles several events at once, so it keeps nothing in its fields. A row
    that events of two keys can change, or an event and a request, needs a `@Version` or a lock
    ([Changing one row from two handlers](../guides/events-and-commands.md#changing-one-row-from-two-handlers)).
  - **Look at your partition keys.** Only the events of one key wait for each other now, so a key names the smallest thing
    whose events must stay in order, and is unique over all tenants.
  - Events and commands use at most half of the connections the host has for new work at once, and those of one plugin a
    quarter: 8 and 4 with a pool of 20. Those that failed before get at most half of these places, and whoever has the
    fewest gets the next one. What waits for a place spends none of its 15 seconds and no attempt.
  - A parked event stays parked until an operator acts. It is not tried again when it arrives again, after a republish or
    when Kafka has lost the subscription's position; before, it was.
  - The host reads each parking topic by itself. One that cannot be read holds back only the partitions its subscription
    gets meanwhile; before, the host forgot what was parked for all of them. `GET /actuator/events` names such a
    subscription under the new member `unread` and lists the others.
  - When a host joins or leaves, only the partitions that change hands stop, and the others go on: the consumers use
    Kafka's `CooperativeStickyAssignor`. Hosts of the version before can stay in the group during a rolling restart. Until
    the last of them is gone, a parked event may still be tried again there, and holds back its partition for about three
    minutes.
  - A replay waits for a place like any event, and answers 503 with `EVENT_HOST_BUSY` when it got none in 30 seconds.
  - Kafka's own tools count a subscription's lag from its first unfinished event, so they count finished ones too.
    `brix.event.subscription.lag` does not. New meters: `brix.event.subscription.handling`, `.window` and
    `.parking.unread.age`.
  - A host reads up to 10,000 events of a partition past the first unfinished one, 100 without an inbox, and up to 12 MB of
    a subscription, shared by its partitions.
  - `event=connection_pool.checked` and `event=connection_pool.too_small` count the events and commands a host handles at
    once, `messagesAtOnce`, instead of one connection for each consumer.
  - Adapter authors: `SubscriptionDelivery.window` opens a `SubscriptionWindow`. `ReceivedRecord` gives its key, its time,
    its size and whether it is parked, and `EventSubscriptionTransport.parked` leaves out the subscriptions it cannot
    tell of.
- **A subscription pauses when one event after another is not done** (root BRX-RS-RESILIENCE-002; standard-link plan
  queue item 52, point 52h, D394). Since events of different keys no longer wait for each other, a broken handler would
  have every event tried six times and parked within minutes. Now ten different events in a row that are not done pause
  the subscription on that host. One event is tried after about 5 seconds, then after 10, 20, 40 and 60, and the
  subscription goes on by itself as soon as one is done. A handler that is broken for eight hours costs about ten parked
  events on each host, and up to ten an hour when the events have only a few keys. See
  [When one event after another fails](../guides/events-and-commands.md#when-one-event-after-another-fails).
  - A pause lasts 24 hours at most (`brix.outbox.relay.max-wait`). Then events are tried and parked as without it, until
    one is done.
  - A run of events that can never be handled pauses the subscription too, and the good ones behind them wait. For a
    subscription that has such runs there is the new setting `brix.outbox.relay.subscriptions-without-pause`: the names
    of those that never pause. `event=event.subscriptions_started` lists them under `without_pause`. A name that no
    subscription of the host has is logged (`event=event.subscriptions_without_pause_unknown`) and changes nothing.
  - New meter `brix.event.subscription.paused`: 1 while a subscription pauses on this host, and after a pause of 24 hours
    until an event is done.
- **A slow endpoint no longer takes the connections of all others** (root BRX-RS-RESILIENCE-003; review of 2026-12-25,
  finding 18; standard-link plan queue item 52, point 52i, D389). One endpoint whose calls took ten seconds had every
  connection the host has for new work, and the other tenants' pages waited for 4 to 17 seconds. Now a call begins only
  while its endpoint has less than a quarter of them, and its plugin less than half: 4 and 8 with a pool of 20. See
  [Connections](../guides/queries.md#host-settings).
  - A request that finds them taken waits a second at most and is then answered 503 `persistence.unavailable`. No more than
    100 requests of a host wait at once, and the plugin that has the most of them waiting is refused first. Messages and
    tasks wait until their deadline; a message spends no attempt.
  - When the first connection of a call is one that a query's provider needs, the query fails with `query.rejected`. That
    does not open the provider's circuit, and is not tried again.
  - The platform console's login is an endpoint and has its limit too.
  - **Look at the size of the pool.** Hikari's default of 10 leaves 2 connections to an endpoint and 3 to a plugin. The
    host logs the numbers at startup, in `event=connection_pool.checked`, or `event=connection_pool.too_small` when the
    pool is small. With a pool other than HikariCP's nobody is limited, and it logs `event=connection_pool.unknown`.
  - New meter `brix.persistence.connections.refused`, by `module`, `kind` and `entry`. A connection refused for this reason
    no longer counts in `brix.persistence.owner.failures`, and `brix.persistence.connections.waiting` counts who waits for
    it.
- **A plugin that waits without a time limit fails its architecture test** (root BRX-RS-RESILIENCE-001; standard-link plan
  queue item 52, point 52j, D392). The plugin profile's new rule `noUnboundedWaits` (`NoUnboundedWaitRule`) refuses
  `join()`, and `get()`, `await()`, `acquire()`, `take()`, `put(element)`, `lock()` and `wait()` without a limit. Return
  the `CompletionStage`, or wait with a limit, as in `get(timeout, unit)`. No plugin of brix had such a wait. See
  [Standard Architecture Rules](../guides/testing.md#standard-architecture-rules).
- **A subscription Kafka does not take holds back no other** (root BRX-RS-MANIFEST-029; review of 2026-12-25, finding 6;
  standard-link plan item 1 of 22, point 45c-2, D397). Until now one topic or consumer group that Kafka refused, such as
  one the host has no right to, kept the host from consuming any subscription, while its health was UP and no alert fired.
  Now each subscription prepares its own topic, group and parking topic, and tries again every 5 seconds. See
  [Operating](../guides/events-and-commands.md#operating).
  - The host's health is DOWN meanwhile and names the subscription and the reason under `failures`, which takes the place
    of `refused`. `brix.event.subscription.consumer.running` is 0 for it from the start. After a failure, both change back
    once the subscription has gone on for 30 seconds without another one; before, a subscription that failed again and again
    looked well in between, and no alert fired.
  - A new subscription that Kafka refuses at first starts, as before, with what was sent since the host started that Kafka
    lets in first. With several hosts, or after a restart, it skips what was sent before that: say where it starts before
    you remove the cause; the guide has the command.
  - A host that has no right to see a subscription's parking topic no longer takes the subscription for a new one, which
    could skip what waited for it: it is DOWN until it has the right.
  - `GET /actuator/events` answers `503` until the plugins have started.
  - A host that stops tells all its subscriptions at once, and waits `brix.outbox.relay.lease-duration` for them together.
    `EventSubscriptionTransport.Consumption` has a new method `beginStop()` for it.
  - Adapter authors: `EventSubscriptionTransport.prepare` takes only the event types no subscription of the host takes, and
    what `consume` starts prepares the broker for its subscription by itself. `Consumption.failure()` says what keeps it
    from being consumed. `EventTransportRefusedException` is gone.
- **A plugin whose jar lacks a class no longer takes the whole host down** (root BRX-RS-BOOT-012, LIFE-007, LIFE-017;
  review of 2026-12-25, finding 9; standard-link plan item 2 of 22, D398). Only exceptions counted as a module's failure
  at the host's start, not Errors such as `NoClassDefFoundError`. The process stayed alive, was never ready and logged no
  ERROR, whether the host required the plugin or not.
  - Whatever a plugin or operational module throws at its start is its own failure now, also a checked exception that it
    does not declare, as Kotlin and Lombok let it. The host leaves an optional one out, as described in
    [A Plugin the Host Leaves Out](../guides/deployment.md#a-plugin-the-host-leaves-out). One whose `health()` fails
    after its start is not ready, and stops only a host that requires it.
  - A host whose plugins cannot start writes one ERROR line, `event=host.start_failed reason=...`, with the failure and
    what it came from, closes its context and calls its `RuntimeShellFatalAction`. The process ends with
    `brix.runtime-shell.fatal-exit-code` (70) instead of 1, also when a thread is still running. The code has to be from
    1 to 255. A test that starts a `STANDALONE` or `LOCAL` host with `RuntimeShellBootstrap.start` and expects it to fail
    needs an action that does not end the JVM.
  - **To do:** have the startup probe in Kubernetes ask `/actuator/health/readiness`. The liveness address answers before
    the plugins start, so a host whose plugin does not come back was never started again. See
    [A Host That Does Not Start](../guides/deployment.md#a-host-that-does-not-start).
- **A handler that throws a checked exception it does not declare fails its call like any other** (standard-link plan
  point 2a, D398). Java does not let it, but Kotlin and Lombok's `@SneakyThrows` do. In a plugin without tables, the
  thread that delivered the message died of it: the message and those after it in its partition stood still until the
  host was restarted, and then again. A task's run was never recorded as ended. The runtime passes it on in an
  `UndeclaredThrowableException` now, so the message is tried again and then parked, and the run counts as failed.
- **Exceptions that are each other's cause no longer hold a thread for good** (standard-link plan point 2b, D398). Java
  lets a plugin or a library build them. Whoever followed such causes to their end never got there, and no deadline ended
  the thread: the message was neither tried again nor parked, an endpoint's caller got no answer, and the thread kept a
  processor busy until the host was restarted. The runtime and its adapters look at 32 causes at most now.
  - An `Error` that an endpoint's handler throws is answered by the runtime, with the envelope of every other failure and
    the code `platform.unknown`. Before, Spring MVC looked for its answer, in the host's own form, and with causes in a
    loop until the host had no memory left.
  - An `InternalError`, with which the JDK says for example that a server has no fonts, fails the call or delivery of
    the handler that threw it, like any other failure. A message whose handler threw one was tried again for good, with
    all that came after it in its partition waiting. Only running out of memory still counts as the process's failure.
- **A circuit that tries a provider or an external service again does not stay shut** (standard-link plan point 2c,
  D398). After its wait it lets a few calls through and judges by them. One that ended without saying anything about the
  other side, such as an external call whose header the HTTP client refuses, kept its place among them; when all were
  gone, every later call was answered `query.circuit_open` or `external_http.circuit_open` until the host was restarted.
  Such a call gives its place back now.
- **Replaying, discarding and resending a message needs the key of an operator** (root BRX-RS-SECURITY-001; review of
  2026-12-25, finding 11; standard-link plan item 3 of 22, D399). Whoever reached the management port could do it, and the
  audit named whomever the request said it was. Now `brix.runtime-shell.operators` names each operator with the SHA-256 of a
  key of their own, and the audit names the operator whose key it was. A management port asks for the key by HTTP Basic,
  before it reads the body, for every request that is not a `GET`, `HEAD` or `OPTIONS`; reading needs none. See
  [Who May Change Something](../guides/deployment.md#who-may-change-something).
  - **Before you update:** give each operator a key and name them in the settings. Until then nobody can replay, discard or
    resend, and the host logs a warning when it starts. A script that changes anything else through a management port, such
    as a log level, needs a key too.
  - The requests of `/actuator/outbox` and `/actuator/events` no longer take `operator`; one that has it is taken as if it
    had not. Without an operator the answer is `401`.
  - The management port takes a body of 16 KiB at most, and waits for it as long as the host's port does,
    `brix.runtime-shell.request-body-timeout`.
  - When the outbox fails after an action was audited, the audit now says so, with `OUTBOX_OPERATION_FAILED`, and the
    answer is `503` instead of `500`.
  - An audit row written before this version holds the name that the request gave, and nothing in it tells it from a later
    one. The schema of these rows, `message-operation-record`, says so from version `1.0.1`.
  - Host authors: `MessageOperationAudit.MessageOperation` has no `principal` any more; `operator` is whom the management port
    authenticated.
- **A host reads no form and no upload before it knows who sent it** (root BRX-RS-MANIFEST-022; standard-link plan item 4
  of 22, D400). Spring Boot read every form sent with `PUT`, `PATCH` or `DELETE` and every multipart body in front of the
  access checks. The runtime now turns both off by default, and an endpoint takes its query from the request's address
  alone, never from a body. A refused caller gets its 401 or 403 from the head of its request. The query is read as
  UTF-8, whatever `server.tomcat.uri-encoding` says, and as it was sent: what a filter of the host's makes of the
  parameters does not reach an endpoint.
  - To do: only for a host with controllers of its own that take them. Set `spring.servlet.multipart.enabled=true` for
    uploads, and `spring.mvc.formcontent.filter.enabled=true` for forms sent with `PUT`, `PATCH` or `DELETE`. Endpoints
    take neither and answer 415 as before. See [Host settings](../guides/endpoints.md#host-settings-and-meters).
- **A sign-in takes a body of 16 KiB at most** (root BRX-RS-MANIFEST-022; standard-link plan point 4a of 22, D400). So
  does every endpoint whose `authentication.mode` is `anonymous`: their requests are a few short fields.
  So does the hosted sign-in of the identity provider, with its session interface for the console (point 4b).
  No endpoint takes JSON of more than 100,000 tokens any more, and the servlet container takes forms of 64 KB at most
  where Spring Boot let them be 2 MB. A body over a limit is answered 413, as one longer than the host takes.
  The host's JSON mapper no longer keeps the names it has read (point 4c), and a management endpoint on the host's own
  port takes 16 KiB too (point 4d). A body with bytes that are not of the charset its `Content-Type` names is answered
  400; an endpoint read U+FFFD in their place (point 4e).
  - To do: only for a host whose own controllers take longer forms, or that defines a `JsonMapper` of its own. Set
    `server.tomcat.max-http-form-post-size` for the one, and see
    [Host settings](../guides/endpoints.md#host-settings-and-meters) for the other.
  - Host authors: `EndpointRequestBody.read` takes the longest body the endpoint takes, in bytes.
- **A refusal names the first 200 errors of a request, and large bodies take turns** (root BRX-RS-MANIFEST-022;
  standard-link plan point 4g of 22, D400). The runtime stops looking after 200 errors, as ASP.NET Core does, so the
  `violations` of `endpoint.invalid_request` are 200 at most, and fewer when their paths are very long. The exponents of
  a request's numbers stand for 1,048,576 zeros in all at most; a number over that breaks the rule `type`. The check of
  a request against its schema ends with the call's deadline: the call is answered 504 `endpoint.deadline_exceeded`, and
  the log says at which `pattern` or keyword it was and for how long (`event=endpoint.schema_slow`). An event whose
  payload is still checked by then is refused with `event.deadline_exceeded`. Bodies longer than 16 KiB are read into a
  tree and checked for as many calls at once as the host has processors. The others wait for their turn, no longer than
  their deadline; a shorter body waits for none. See
  [Host settings](../guides/endpoints.md#host-settings-and-meters).
  - Host authors: `EndpointRequestBody` has a new method `receive(int longest)`, which receives the body and tells its
    length before the tree is built. One that does not implement it is read as before, and its bodies take no turns.
- **A relay that is stuck shows** (standard-link plan item 6 of 22, D402). When a call of the relay hung, or every pass
  failed, its thread was alive and the outbox's gauges stood still at values that look well. The new gauge
  `brix.outbox.relay.last.pass` (Prometheus `brix_outbox_relay_last_pass_seconds{outbox}`) is the time at which this host's
  relay last got through a pass or a message of one. Alert when it is more than five minutes old. See
  [Operating](../guides/events-and-commands.md#operating).
  - `OutboxRelayGroup.isReady()`, `OutboxRelayManagedResource.isReady()` and `getLastFailure()` are gone; nothing read them.
    `OutboxRelayMetrics` has a new method `recordProgress(Instant)`, which does nothing unless you override it.
- **A message type that cannot leave holds back no other type** (root BRX-RS-MESSAGE-027; standard-link plan item 7 of 22,
  D403). A message in the outbox waited for every earlier one of its partition key, also of another type. While Kafka
  refused one type, the others of the same key waited too, for up to 24 hours. Now it waits for the earlier ones of its own
  type and key, which is the order that is promised: there has never been one across types.
  - A subscriber that needs an order across the types of one aggregate compares the version in the payloads, as before. See
    [Ordering](../concepts/event-model.md#ordering), which now also says what has always been so: two units of work that run
    at the same time have no order between them.
  - A relay finds what may leave in one pass over what waits. It compared the waiting messages of a key with each other: 19
    seconds for 100,000 messages of 200 keys in our measurement, now less than one. The database ends a relay's statement
    after 30 seconds, so nothing of a larger backlog would have left any more.
  - Authors of an `OutboxMessageStore` of their own: `claimDue` holds messages back by type and key.
- **Types that Kafka does not take keep no other type from leaving** (standard-link plan point 7a, §10.341). While the
  sends of two types of one outbox ran into their time limit, their waiting messages filled the relay's batches in turn: in
  an hour of our simulation, no message of a third type left. A refused type now stays out of the batches until Kafka takes
  one of its messages. After the others, one refused type per pass gets a batch of its own once its pause is over, and the
  pause doubles with each refusal in a row. For as long as the refused send took, a minute at most, the others then
  have the relay for themselves.
  - Authors of an `OutboxMessageStore` of their own: implement `claimDueOf`, which claims due messages of one type.
- **Who sends a message is checked before it leaves** (root BRX-RS-MESSAGE-014, item 1; standard-link plan item 8 of 22,
  D404).
  - An outbox holds the messages of the plugin it belongs to. The relay parks a row that names another producer, with
    `OUTBOX_INVALID_ROW`. The event and the command bus have always written the right one.
  - Under the `prod` or `production` profile the Kafka brokers need an authorizer, so that only the hosts write to the
    platform's topics. Without one a host sends and consumes nothing and its health is DOWN, until the brokers have one.
    Look at your brokers before you upgrade. The deployment guide says how, and which rights a host needs:
    [Rights at the Brokers](../guides/deployment.md#rights-at-the-brokers).
  - `JdbcOutboxMessageStore` takes the id of the plugin the outbox belongs to. `KafkaClientSettings.production()` replaces
    `minimumPartitions()`, and `KafkaEventBroker` takes it in place of the number.
- **The rows a unit of work changed are written in the order of their ids** (standard-link plan item 10 of 22).
  Hibernate wrote them in the order they had been read in. Two units of work that changed the same two rows after they
  had read them the other way round could each lock one and wait for the other, and PostgreSQL ended one of them with
  `persistence.lock_timeout`. The platform now turns `hibernate.order_updates` on, so one waits for the other and both
  succeed. Rows that are deleted, locked by a query or written before the commit keep the order of the calls: see
  [Row locks](../guides/backend-development.md#row-locks). A host that sets
  `spring.jpa.properties.hibernate.order_updates` itself keeps its value. To do: a unit of work in which one row gives
  up a unique value and another takes it writes the first with `saveAndFlush` before it changes the second.
- **A host with two plugins of one `storageId` does not start** (root BRX-RS-MESSAGE-023; standard-link plan item 11 of
  22, D407). It started, and both plugins shared one outbox, one inbox and one history of migrations. The error names both
  plugins. To do: nothing, unless two of your plugins have one `data.storageId`. Then give the one that has no data yet
  another, or move its tables first.
- **A plugin whose `storageId` has 29 to 31 characters starts on PostgreSQL** (standard-link plan item 12 of 22, D408).
  The host could not create the table in which it keeps the history of such a plugin's command outcomes, or of its
  replayed endpoint results: PostgreSQL cuts names after 63 characters. These tables have shorter names now, and those
  that are there keep theirs. To do: nothing.
- **An endpoint's answer leaves out a member that has no value, as a message does** (root BRX-RS-MANIFEST-034;
  standard-link plan item 15 of 22, D411). The runtime writes every answer by the rules of an event's payload, and the
  host's JSON settings no longer reach it. A member that is `null` was sent as `null` before; now it is not there. An
  answer kept for a repeated call is written the same way.
  - To do in a plugin: a response schema that lists a member under `required` and lets it be `null` gets a new major
    version, in which the member is optional and has its plain type. Until then the host answers such a call 500 and
    logs `event=endpoint.response_invalid`.
  - To do in a client: read a missing member as "no value". `platform-admin/bootstrap-status` and
    `platform-admin/installation-quota` are at 2.0.0 for this.
- **A message without a value that its handler's type needs is parked** (root BRX-RS-MESSAGE-032 item 4; standard-link
  plan item 16 of 22, D412). A member that was missing from an event or a command, and that the handler's type declares
  as a primitive, read as `0` or `false`: an amount nobody sent. The payload does not decode now, and is parked as
  `EVENT_PAYLOAD_INVALID`, or the command as `COMMAND_PAYLOAD_INVALID`.
  - Nor is a value made to fit another type any more. A `long` kept the 10 of `10.50`, a `LocalDate` the day of a
    date-time, an enum took the constant at a number's index, a `boolean` was `true` for a 5, and an `OffsetDateTime`
    lost the offset it was sent with. The first four do not decode now; the offset stays.
  - To do in a plugin: declare a member that the contract does not require as `Integer`, `Long` or `Boolean`, and say in
    the handler what its absence means. Make a payload type a record: a plugin does not start when a handler's payload
    type is another class with a primitive that its constructor does not take. No plugin of either repository had one
    to change.
  - While hosts of two versions run, replay no message with one of these codes: the earlier version reads it as `0` again.
- **An error of a plugin's own keeps its code when a persistence failure caused it** (root BRX-RS-MANIFEST-022;
  standard-link plan item 17 of 22, D413). A unit of work answered with the `persistence.*` code it found among the causes
  instead, so a plugin kept its own code only by leaving the cause out. The platform's own errors were replaced in the
  same way, such as `query.provider_failed` for a provider whose database was out of reach. A command whose handler throws
  such an error is rejected with that error's code when the category of the failure behind it rejects too, as a
  duplicate's does. Otherwise, as behind a foreign key that refused a write, it is tried again, or waits for the
  database, as before.
  - To do: nothing. Put a cause back that you left out for this. A caller that was answered `persistence.*` where the plugin
    throws an error of its own is answered with that error's code and status now.
- **`publishIntegration` throws a `PersistenceCapabilityException` when the database does not take the event's row** (plan
  item 17 of 22, D413), where Spring's own exception reached the plugin. `command.outbox_append_failed` and
  `audit.policy_use_write_failed` carry it as their cause, so an event or a command whose handler ran into one of them
  waits for a database that is out of reach.
- **A unit of work fails when a read-only section inside it refused a write, also when your code caught the refusal** (plan
  item 17 of 22, D413): `persistence.read_only_violation`. It rolled everything back before, too, and told its caller that
  the work was done.
- **A token is read with the platform's JSON library** (standard-link plan point 20a). The library that checks tokens
  brought a reader of its own, with other settings than the host's. A token with anything after its JSON is malformed
  now, as one that names a member twice was. The log names the kind of error of a refused token, no longer the library's
  message. `platform-auth` does not bring `jjwt-jackson` any more: a host that signs or reads tokens with JJWT itself
  names it in its own `pom.xml`.
- **No call to an external service goes out inside a unit of work** (root BRX-RS-DATA-048; standard-link plan item 22 of
  22, D418). `ExternalHttpCapability` refuses it with `external_http.in_unit_of_work` before anything is sent: a slow
  service held the unit of work's database connection for as long as it took, and what it changed outside stayed when the
  unit of work was rolled back. No plugin in this repository or in the samples made such a call.
  - To do: call from a task that declares `transaction: none` and keep the answer in a unit of work of its own; see
    [External services](../guides/external-services.md#where-a-plugin-may-call). A plugin without tables calls as before,
    unless another plugin's handler asked it. Change nothing outside from either place, such as a payment.
  - A host that makes an `ExternalHttpRuntime` itself says whether a unit of work is open
    (`OwnerPersistenceProvider.inUnitOfWork()`, new).
- **A request that is under way does not undo a logout** (identity-auth BRX-IA-SESSION-005). It wrote the session back
  when it had renewed the tokens or recorded the session's use, also when a logout had removed the session in between,
  or a new login or a switch of the tenant had replaced it. Whoever still had the cookie's value could go on until the
  access token ran out, 15 minutes at most. A switch of the tenant that finishes after a logout in another tab opens no
  session any more, either.
- **A login lands below the console's path, or on it.** `returnTo` could leave it with an encoded `..`, though not the
  site; one with a broken percent-encoding was answered 500 after the login.

---

## [3.0.0] - 2024-01-15

### 🚀 Major Release - Runtime Shell Architecture

This release introduces the **Runtime Shell Architecture**, a fundamental shift in how plugins interact with infrastructure.

### ✨ Added

- **Capability Contracts** - All infrastructure accessed through interfaces
  - `DataAccessCapability` - Database operations
  - `CacheCapability` - Caching operations
  - `EventBusCapability` - Event publishing/subscribing
  - `HttpCapability` - HTTP client
  - `FileStorageCapability` - Object storage
  - `LockCapability` - Distributed locks
  - `MessageQueueCapability` - Message queues
  - `SchedulerCapability` - Job scheduling

- **Architecture Guard** - ArchUnit-based enforcement of 13 red-line rules
  - Adapter isolation rule
  - No cross-plugin dependencies rule
  - Ultra-thin host rule
  - And 10 more...

- **Shared Runtime** - Single React instance across all plugins
  - `@brix/shared-runtime-web` package
  - Prevents multiple React instances error

- **Event-Driven Communication** - Cross-plugin events
  - Domain events (within plugin)
  - Integration events (across plugins)
  - Idempotent event handlers

- **Plugin Archetype** - Maven archetype for new plugins
  ```bash
  mvn archetype:generate -DarchetypeGroupId=io.brix ...
  ```

### 🔄 Changed

- **Java 17 required** (was Java 11)
- **Spring Boot 3.2** (was 2.7)
- Package structure: `io.brix.runtime.sdk.api.*`
- Frontend imports from shared-runtime

### 🗑️ Removed

- Direct JPA access in plugins
- Direct Kafka/Redis access in plugins
- `@Repository` annotation in plugin code
- `@KafkaListener` annotation (use `@EventHandler`)

---

## [2.7.0] - 2023-10-01

### ✨ Added

- Spring Boot 2.7 support
- Improved plugin discovery
- Better error messages

### 🐛 Fixed

- Memory leak in event processing
- Connection pool exhaustion under load

---

## [2.6.0] - 2023-07-15

### ✨ Added

- Multi-tenant support
- Async event processing
- Health check endpoints

### 🔄 Changed

- Upgraded Kafka client to 3.4
- Improved startup time by 30%

---

## [2.5.0] - 2023-04-01

### ✨ Added

- Plugin hot-reload in development
- OpenAPI 3.0 documentation generation
- Metrics export to Prometheus

### 🐛 Fixed

- Race condition in cache invalidation
- Timezone handling in date serialization

---

## [2.4.0] - 2023-01-15

### ✨ Added

- GraphQL support
- Batch processing utilities
- Rate limiting

### 🔄 Changed

- PostgreSQL 15 support
- Redis 7 support

---

## [2.3.0] - 2022-10-01

### ✨ Added

- Plugin dependency management
- Circular dependency detection
- Plugin versioning

### 🐛 Fixed

- Transaction rollback on event failure
- Memory usage optimization

---

## [2.2.0] - 2022-07-01

### ✨ Added

- Event sourcing support
- Saga pattern helper
- Outbox pattern implementation

---

## [2.1.0] - 2022-04-01

### ✨ Added

- Distributed tracing
- Log correlation
- Performance profiling

---

## [2.0.0] - 2022-01-01

### 🚀 Major Release

- Initial public release
- Modular plugin architecture
- Event-driven communication
- Multi-database support

---

## Version Policy

Brix follows [Semantic Versioning](https://semver.org/):

- **Major** (x.0.0): Breaking changes, architecture shifts
- **Minor** (0.x.0): New features, backward compatible
- **Patch** (0.0.x): Bug fixes, security patches

## Support Policy

| Version | Status | Support Until |
|---------|--------|---------------|
| 3.0.x   | Active | Current       |
| 2.7.x   | LTS    | Jan 2025      |
| 2.6.x   | EOL    | Jul 2024      |
| < 2.6   | EOL    | -             |
