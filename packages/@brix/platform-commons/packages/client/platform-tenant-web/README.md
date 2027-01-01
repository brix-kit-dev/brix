# @brix-sdk/platform-tenant-web

Tenant web plugin contract for the ACTIVE Runtime Shell baseline.

This package exposes the manifest-backed route assembly of the staff console (`/tenant`), which
runs on the BFF session of the identity protocol surface. Tenant context, selector and
switcher helpers are not part of the current clean package surface.

## Public Surface

| Export | Contents |
| --- | --- |
| `@brix-sdk/platform-tenant-web` | Constants, UI manifest, route and menu snapshot helpers, the pages of the staff console |

## Usage

```tsx
import { createPlatformTenantMenuSnapshot, createPlatformTenantRouteSnapshot } from '@brix-sdk/platform-tenant-web';
```

## Pages

| Address | Page | Permission |
| --- | --- | --- |
| `/tenant` | Home: who is signed in, and for which tenant | `tenant:profile:read` |
| `/tenant/members` | The members of the tenant, from `GET /api/tenant/members`; a plain member sees only themselves. Below them the invitations that nobody has accepted yet, for whoever holds `tenant:member:invite` | `tenant:member:read` |

Whoever holds `tenant:member:invite` can invite a colleague there, send an invitation again and take it back
(`/api/tenant/member-invitations`). The role of an owner, and the invitations that give it, are for holders of
`tenant:owner:transfer`. What somebody may not do is not offered to them; the server refuses it in any case.

## Accepting an invitation

Invitees set up their account and accept the invitation on the hosted pages of the identity
protocol surface (`/auth/setup`, `/auth/invitation`; identity-auth BRX-IA-ONBOARD-002), never in a
console. The links carry their one-time token in the URL fragment. Acceptance itself is the tenant
Owner's entry `POST /api/tenant/first-owner-invitations/accept`.

## Architecture

`platform-tenant-web` is a frontend plugin surface. Host code consumes route
snapshots and Runtime capabilities; package internals keep the standard
`Page -> Hook -> Repository -> HttpCapability` layering.

Tenant login, tenant selector and tenant switching must be reintroduced only
through the ACTIVE multi-tenant/auth contracts, not through legacy direct
tenant-id switching APIs.
