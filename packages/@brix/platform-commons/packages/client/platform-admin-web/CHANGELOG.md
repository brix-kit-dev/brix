# Changelog — @brix-sdk/platform-admin-web

All notable changes to this package are documented here.

## [Unreleased]

### Added

- The page of the host's messages, `/platform/messages` (`PLATFORM_ADMIN_ROUTES.MESSAGES`), with an entry in the menu and
  a card on the first page for who holds `platform:message:read`: how many messages wait and have stopped, what each
  module has before it, the latest messages by type, status, id and time, and one message on its way to the modules that
  take it. What a message says takes a click of its own and `platform:message:read-payload`; it is shown as the text the
  server gives, and where the server left a value out the page says so. The page changes nothing and asks again only when
  somebody does: each look is in the platform audit.
- `PLATFORM_ADMIN_ZH_CN`, the Chinese texts of that page, of the pages of the administrators and of the tenants and of the
  errors, for a host to hand to its i18n capability. Without it they are in English, as the other pages are.

### Changed

- The page of the administrators, `/platform/admins`, adds, resets and revokes: the server refused what its forms sent. It
  says who can sign in, who has not finished their setup, whom an operator keeps out and who has been revoked, and when
  each one last signed in, warns while only one can sign in, and offers no button that would come to nothing. The forms
  say what happens at once, ask why, and for a reset how one has made sure of the person, and after that show only that
  the link has been sent, and to which address. Each write has an `Idempotency-Key`, which a retry of the same form keeps:
  when nobody knows whether it has been done, the form says to press the same button again.
  - `PlatformAdminDto` is what the server answers: `adminId`, `mfaEnabled` and `notes` are new, `id`, `displayName`,
    `role`, `createdBy`, `lastLoginIp` and the `revoked…` members are gone. `CreatePlatformAdminRequest` has no
    `displayName` and `role`, and `ResetPasswordRequest` takes the place of `ResetPasswordResponse`.
  - The texts are `I18N_KEYS.admins`. Of `I18N_KEYS.admin` only the four that other pages use are left.
- The page of the tenants takes a tenant out of use and puts it back: the server had no endpoint for its button. The form
  says what happens at once and asks why, and only a tenant in use or out of use has a button.
  `PlatformTenantRepository.updateStatus` takes an `Idempotency-Key` last, which `useUpdateTenantStatus` keeps for a retry
  of the same form, and both answer nothing; `UpdateTenantStatusRequest` is `status`, `ACTIVE` or `DISABLED`, and `reason`.
- The page of the tenants says a tenant's state in words, not by the server's name for it. The language of the mail to a
  first owner is left to the host unless somebody types one; it was `en-US`.
- Tables, the tags of a state, what a page shows while it loads, when it is empty and when it failed, and what the guards
  say come from the UI adapter of the host; the package drew its own. On a phone a row is still a card.
- The audit log names the first tenant of a record that concerns many, says how many more there are, and unfolds them:
  one look at messages may see those of a hundred.
- The pages say in words what has become of a request that failed, with the error's code and, if the answer names it, the
  trace that an operator finds it by in the log, or with what to do when the person can put it right. They showed the
  status only, such as `HTTP 404`.
- ESLint runs the architecture rules on this package's own files through the `configs.ui` preset of
  `@brix-sdk/eslint-config-architecture`, which parses TypeScript itself (standard-link queue item 19, 19b). The
  BrixUI, design token, role literal and test id rules now reach `src/`: they selected files by the path
  `**/platform-admin-web/src/**`, which never matched when the package linted its own directory. The action button that
  they found on a page that is still there has the `data-testid` `platform-bootstrap-sent-login`. The package no longer
  depends on `typescript-eslint`.
- The License / quota page, its menu entry and its dashboard card check `PLATFORM_ADMIN_PERMISSIONS.TENANT_READ`, as
  the backend's `GET /api/platform/license/quota` now does. `PLATFORM_ADMIN_PERMISSIONS.LICENSE_READ` is removed:
  `platform:license:read` is not in the super-admin permission catalog.
- Creating a tenant, and creating, resending or revoking a FIRST_OWNER invitation, sends an `Idempotency-Key`. A retry
  of the same form keeps its key, so once the backend has committed it gives the first answer again and nothing is
  created or sent twice; a retried revoke hears that it went through. Resending after a resend went out takes a new key:
  that is another e-mail. So does a revoke after a revoke went through. `PlatformTenantRepository.create`,
  `createFirstOwnerInvitation`, `resendFirstOwnerInvitation` and `revokeFirstOwnerInvitation` take the key as their last
  argument; the revoke is a `DELETE` through `http.request`.
- Creating the first platform administrator sends an `Idempotency-Key` too. The backend keeps its answer under the
  bootstrap session and the key, so a retry of the same form keeps both: the bootstrap page holds the session in memory
  until the first admin is created, and opens a new one only when it has none, or the one it has was refused or ends
  within 15 seconds. `PlatformBootstrapRepository.createFirstAdmin` takes the session's CSRF token and the key, both
  required.
- The bootstrap page opens its session at the BFF, `POST /bff/bootstrap/session`, and never sees its token: it keeps
  the CSRF token, and the browser the session's cookie. `PlatformBootstrapSessionResponse` is `csrfToken` and
  `expiresIn`. Once the bootstrap is over, `/platform/bootstrap` leads to `/platform` with a page load, where the login
  asks for the passkey; it led to `/platform/login`. When the backend refuses the form, the page says what to do, in the
  new texts `bootstrap.refused*`; it showed the number of the answer.
- The page after the first administrator was created names the steps of the hosted setup page, a passkey and recovery
  codes, and "Sign in" leads to `/platform` with a page load, where the login asks for the passkey. The texts
  `bootstrap.sentNextSetup` and `bootstrap.sentNextMfa` are `bootstrap.sentNextPasskey` and `bootstrap.sentNextCodes`
  now; four `bootstrap.sent*` texts that no page used are gone.
- The dashboard's fifth card leads to `/platform/me/security`, one's own passkeys and recovery codes; it led to the page
  that changed one's password. Its texts are `dashboard.cardAccountSecurity*`.
- The guard of the console's pages sends nobody to a login: it says that one has to sign in, or that the account cannot
  open the page. The host sends people to the login at the BFF before it shows a page.

### Removed

- The login with a password: the pages `/platform/login`, `/platform/login/totp`, `/platform/setup` and
  `/platform/me/password`, their hooks, repositories and texts, `PLATFORM_ADMIN_ROUTES.LOGIN`, `LOGIN_TOTP`, `SETUP` and
  `CHANGE_OWN_PASSWORD`, the addresses in `PLATFORM_ADMIN_API` of the endpoints they called and of the logout, their
  request and response types, and the guard policy `setup-only`. The UI Manifest no longer names the permission to change
  one's own password. The package no longer depends on `qrcode`, and has no images of its own.
- `PlatformTenantDto.memberCount`, with the column and the sum on the tenants' page. The server has never sent it, so the
  page showed 0.
- `TenantAuthGuard`: no page used it, and it led to `/login`, which no host has.
- `PLATFORM_TENANT_TRANSITIONABLE_STATUS`: what can become of a tenant depends on its status.

### Fixed

- Once a tenant's first owner's invitation is revoked, its window lets another address be invited. Opened again, it took
  the revoked one for an invitation that waits.

## [3.2.0] — 2026-05

### Added — Platform Super-Admin Web v2.0

- Repositories for platform auth, TOTP login, setup, bootstrap, admins, tenants, and audit.
- Hooks for platform login, TOTP login, setup, bootstrap, super-admin list/create/revoke/reset, own-password change, tenant lifecycle, and audit queries.
- Pages for `/platform/login`, `/platform/login/totp`, `/platform/setup`, `/platform/bootstrap`, `/platform/bootstrap/sent`, dashboard, admins, tenants, audit, and own-password change.
- Guards for platform-authenticated routes, setup-only routes, bootstrap-only routes, and tenant route separation.

### Security

- Create and reset flows never render or copy plaintext credentials.
- Bootstrap create-first-admin never reads setup tokens from API responses or builds setup URLs client-side.
- Permission gating uses `PLATFORM_ADMIN_PERMISSIONS` and has no `|| true` bypass.

### Architecture

- View → Hook → Repository layering is preserved.
- All HTTP calls go through `HttpCapability`.
- All UI rendering goes through `useUI()` and `useTheme().tokens`.
- No direct dependency on concrete UI libraries or enterprise plugins.
