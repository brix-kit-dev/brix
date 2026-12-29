# Changelog — @brix-sdk/platform-admin-web

All notable changes to this package are documented here.

## [Unreleased]

### Changed

- ESLint runs the architecture rules on this package's own files through the `configs.ui` preset of
  `@brix-sdk/eslint-config-architecture`, which parses TypeScript itself (standard-link queue item 19, 19b). The
  BrixUI, design token, role literal and test id rules now reach `src/`: they selected files by the path
  `**/platform-admin-web/src/**`, which never matched when the package linted its own directory. The four action
  buttons they found get a `data-testid`: `platform-bootstrap-sent-login`, `platform-login-totp-back`,
  `platform-setup-login` and `platform-setup-totp-secret-copy`. The package no longer depends on `typescript-eslint`.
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
