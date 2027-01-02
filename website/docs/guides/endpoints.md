---
id: endpoints
title: Endpoints
sidebar_label: Endpoints
sidebar_position: 5
---

# Endpoints

This chapter is for plugin authors. It shows how an HTTP endpoint is declared, how its handler is written, and what
the runtime's dispatcher does before and after the handler runs. A plugin writes no Spring MVC code: no controller,
no request mapping, no filter.

The samples `sample-orders` and `sample-shipping` use every part of it. They run end to end in `sample-e2e`.

## What the dispatcher does

For each request, in this order (root BRX-RS-MANIFEST-022):
1. Finds the route: method and path, with literal path segments before variables ([Routes](#routes)).
2. Starts the call's server span, in a new trace ([Traces](#traces)).
3. Checks the caller, the tenant context, the permissions the manifest names and, where it asks for one, the [recent
   proof of who it is](#a-recent-proof-of-who-it-is). It looks only at what the host verified about the caller, never at
   the request. A call it refuses gets 401 or 403, whatever its request ([Failures](#failures)). A call whose token the
   host cannot check now never gets this far: it is answered 503.
4. Builds the request. Only now does it read the body, once, with every decimal digit; the body has to be JSON:
   `application/json` or `application/*+json`. The request is the body of a `POST`, `PUT` or `PATCH`, which has to be
   a JSON object (`null`, a list or a number is not one), or the query parameters of any other method, together with
   the path variables. It checks them against the request schema. A request that breaks it never reaches your handler.
5. Takes one of the endpoint's permits, or answers 503 at once when all are taken ([Deadlines and
   limits](#deadlines-and-limits)).
6. On an endpoint that [replays its results](#repeating-a-call), checks the call's key.
7. Opens your plugin's unit of work: read-only for `GET` and `HEAD`, read-write otherwise, bound to the verified tenant.
   Its transaction ends at the call's deadline.
8. On such an endpoint, takes the key. A repeated call gets the first answer here, and your handler does not run.
9. Calls your handler and waits for its answer, no longer than the deadline.
10. Checks the answer against the response schema and the deadline once more, commits, and answers with the status
    the manifest declares. The answer is JSON whatever the caller's `Accept` says, as every refusal and failure is: by
    now your handler's writes have committed. An answer without a body, a `204`, has no content type. The runtime writes
    it as it writes [the payload of an event or a command](./events-and-commands.md#the-payload-on-the-wire), whatever
    the host's JSON settings say: a member whose value is `null` is left out, a `BigDecimal` keeps its digits, an
    `Instant` is RFC 3339 text. So a response schema gives an optional member its plain type and does not list it under
    `required`, and a client asks whether the member is there.

## Declaring an endpoint

```yaml title="sample-orders-server: META-INF/brix/plugin-manifest.yaml"
endpoints:
  provides:
    - endpointId: sample-orders.place.v1
      transport: http
      method: POST
      path: /api/sample-orders/orders
      request:
        schemaRef: brix://schemas/sample-orders/place-order-request/1.0.0
      response:
        schemaRef: brix://schemas/sample-orders/placed-order/1.0.0
        status: 201
      handlerId: sample-orders.place.v1
      authentication:
        mode: required
        policyRef: tenant-actor
      authorization:
        permissions:
          - sample-orders:order:place
        decision: all
        resourcePolicyRef: granted-scope
      tenantContext:
        mode: required
        sourcePolicyRef: authenticated-tenant
      timeout:
        policyRef: endpoint-default
      idempotency:
        mode: required
        retentionPolicyRef: idempotency-24h
```

Every policy reference names a policy the runtime knows; the sections below list them. With a name it does not know, a
field left out or a field it has no use for, the host does not start, even when it is an optional plugin's: the runtime
never fills one in (root BRX-RS-MANIFEST-017, MANIFEST-018).

- `response.status` is what a success answers with: `200` (the default), `201`, `202` or `204`.
- Put the request and response schemas in your api artifact, under `META-INF/brix/schemas/`. For a `GET` the request
  schema describes the query parameters and path variables.
- An endpoint's schemas, and every schema they refer to with `$ref`, must be on the plugin's class path; the plugin
  does not start otherwise.
- A published schema version never changes, an endpoint's no more than a query's. The module that ships the file
  pins it in `src/main/brix/contracts.api` and runs `ContractSourcesTest`, so editing it fails the build; publish a
  change as a new version (see [Queries](./queries.md#1-write-the-contract)).
- `idempotency.mode` is `required` for a write the caller may repeat safely ([Repeating a call](#repeating-a-call)),
  or `not-applicable`. A write that is `not-applicable` is idempotent by its business key, or creates a new resource
  each time. `optional` is refused.

## Who may call

`authentication`, `authorization` and `tenantContext` say who may call the endpoint, on which data and in which tenant.

`authentication.policyRef` names the token the endpoint takes. Each name belongs to one `mode`:

| `mode` | `policyRef` | Who calls |
|---|---|---|
| `required` | `tenant-actor` | A tenant's staff |
| `required` | `tenant-subject` | A tenant's end users |
| `required` | `platform-token` | Platform administrators |
| `required` | `identity-token` | Somebody who has just signed in and not chosen a tenant yet: no permission and no tenant |
| `required` | `bootstrap-setup` | The bootstrap session of a fresh install ([Operational endpoints](#operational-endpoints)) |
| `anonymous` | `approved-anonymous` | Whoever sends the request ([Endpoints open to everybody](#endpoints-open-to-everybody)) |

`authorization.resourcePolicyRef` names what decides on which data the caller may act:

| `resourcePolicyRef` | Declared with | What decides |
|---|---|---|
| `granted-scope` | `permissions` and `decision`, which is `all` or `any` | The scope of the permissions the caller holds: the tenant's data or the caller's own. Your handler reads it from `access()` and applies it to its queries. A permission of `platform-token` or `bootstrap-setup` carries no scope: it is not limited to a tenant's data. |
| `public-data` | `tenant-subject` or `approved-anonymous`, on a `GET` without `permissions` | Nothing: the owner shows this data to everybody. Never personal data. Staff use an endpoint that asks for a permission, and so does whoever changes the data (multi-tenant BRX-TENANT-AUTHZ-011). |
| `request-credential` | `identity-token` or `approved-anonymous`, without `permissions` | The credential the request itself carries, such as a one-time invitation token. Your handler checks it and acts on what it was issued for, nothing else. |

`tenantContext.mode` says whether a call has a tenant, which is always the one in the verified token:

| `mode` | `sourcePolicyRef` | Goes with the `policyRef` |
|---|---|---|
| `required` | `authenticated-tenant` | `tenant-actor` or `tenant-subject`. A call without a tenant is refused. |
| `optional` | `authenticated-tenant` | Any but `platform-token`, `identity-token` and `bootstrap-setup`, whose callers have no tenant |
| `forbidden` | None | Any but `tenant-actor` and `tenant-subject`, whose tokens always carry a tenant. A call with a tenant is refused. |

There is one exception: an entry whose request resolves its tenant through a cross-tenant access the platform has
registered names that access with `forbidden`. Only `platform-tenant`, which owns these, may declare one.

### A recent proof of who it is

Some operations do great harm in the wrong hands, such as creating a tenant with the session that somebody has left open.
Their callers prove who they are again when they last did so more than a few minutes ago (root BRX-RS-SECURITY-015). An
endpoint declares it with `stepUp`, in `platform-operational.yaml` and, since 3.4.0, in a plugin's manifest:

```yaml title="META-INF/brix/plugin-manifest.yaml"
authentication:
  mode: required
  policyRef: tenant-actor
  stepUp:
    acr: brix:aal2
    maxAgePolicyRef: staff-step-up
```

Each `policyRef` has one way to ask, and the host does not start with any other (identity-auth §12):

| `policyRef` | `acr` | `maxAgePolicyRef` | What it asks for |
|---|---|---|---|
| `platform-token` | `brix:aal2-phr` | `platform-step-up` | The administrator's passkey, used in the last 5 minutes |
| `tenant-actor` | `brix:aal2` | `staff-step-up` | Both factors of somebody of the tenant's staff, their password and a code, completed in the last 15 minutes. A passkey is as good. |

- The time runs from the moment they used their passkey or gave the right code, which comes after the password. The host
  may set [another time](#host-settings-and-meters). A session that is renewed is no new proof, and neither is a change
  to another tenant or a second session of the same login.
- The runtime checks it last of all that concerns access, after the permissions, and before it reads the body or takes the
  `Idempotency-Key`. Whoever has no recent proof gets 401 `auth.step_up_required`, with the challenge of RFC 9470 in
  `WWW-Authenticate`: the `acr_values` and the `max_age` that would do. Nothing has been done. The log says
  `event=endpoint.step_up_required`, with the endpoint and the caller as `actor`.
- Each console asks in a small window, the platform's for the passkey and the tenant's for the password and a code, and
  sends the same call once more, with the same key. The page stays as it is, and does nothing for this itself. A script
  that acts with a console session signs in again first.
- Of `platform-tenant`, every endpoint asks for it whose permission does more than read the profile, the members or the
  audit of the tenant (multi-tenant §9.8.2). `PlatformTenantEndpointContractTest` fails for one that does not.

Which endpoints of the platform declare it is a list of the super-admin blueprint (BRX-SA-AUTH-007).
`PlatformAdminEndpointAuthorizationTest` has a copy of it, and a list of the platform administrators' other endpoints. It
fails for a new endpoint that is on neither: whoever adds one decides whether its callers prove who they are.

### Endpoints open to everybody

An endpoint whose `mode` is not `required` reaches its handler with whoever sends the request, so a manifest does not
decide that alone. The platform keeps the list of the ones it has approved, `ApprovedOpenEndpoints` in
`runtime-orchestrator` (root BRX-RS-SECURITY-001). The host compares each such endpoint with it, by module, id, method,
path and mode, and does not start when one is not on it. Adding one is a security decision, and a change of that file.

## Routes

A path is a list of segments. A variable takes a whole segment, such as `{orderId}`; its name is a letter followed by
letters, digits or `_`. `/orders/{id}.json` and a name used twice are refused.

The host refuses to start when two endpoints of one method are the same route (root BRX-RS-MANIFEST-023). They are
the same when they differ only in variable names, duplicate or trailing slashes, letter case or percent-encoding:
`/api/items/{id}`, `/API/Items/{key}/` and `/api/%69tems/{id}` are one route.

When several routes match a request, the one with a literal segment where the others have a variable, at the first
segment where they differ, answers. Of these two, `GET /api/v1/tenants/by-code/members` goes to the first:

```text
GET /api/v1/tenants/by-code/{code}
GET /api/v1/tenants/{tenantId}/members
```

A request matches literal segments exactly, after decoding; path variables arrive decoded. A request path with a
broken encoding or a `.` or `..` segment matches nothing.

Two prefixes are not yours:
- `/api/platform/**` belongs to the platform's operational modules; a plugin endpoint there stops the host.
- `/oauth2/**`, `/.well-known/**`, `/auth/**` and `/bff/**` belong to the identity protocol surface; no endpoint may take
  them.

## Repeating a call

A client that gets no answer cannot tell whether its request took effect. On an endpoint that declares
`idempotency.mode: required`, it sends the request again and the runtime makes that safe (root BRX-RS-MANIFEST-018).
`sample-orders` does this for placing an order:

```http
POST /api/sample-orders/orders
Idempotency-Key: 6f1c2a3e-order-1
```

- The first call takes the key in your unit of work, runs your handler, and keeps the status and the body with your
  writes. All of it commits together.
- A later call with the same key and the same content gets that answer again, every number with the digits it had,
  with the header `Idempotent-Replayed: true`. Your handler does not run. The content is compared by a fingerprint of
  the request: members in another order, or a field left out instead of sent as null, are the same content. A number
  counts by its value, to the last digit: `19.9` and `19.90` are the same, `12345678901234567.89` and
  `12345678901234567.88` are not.
- A call that fails keeps nothing, because everything rolls back. It can be tried again with the same key, and your
  handler runs again. The one exception is a commit to which the database gave no answer. The caller gets 503
  `persistence.unavailable`, but the writes may be there. If they are, the repeat gets the kept answer.
- A key belongs to the endpoint, the tenant and the caller. Other callers can use the same key and never meet.
- The runtime keeps a key for at least 24 hours, and until the cleaning has removed it a later call still finds it.
  `retentionPolicyRef` names how long: `idempotency-24h` is the only name for now. The endpoint always names it, and one
  that is `not-applicable` never does.

| Code | Status | When |
|---|---|---|
| `endpoint.idempotency_key_required` | 400 | The call has no `Idempotency-Key`, or the key is not 1 to 128 visible ASCII characters |
| `endpoint.idempotency_in_progress` | 409 | Another call with the key has not finished. The runtime does not wait for it. Try again shortly. |
| `endpoint.idempotency_conflict` | 422 | An earlier call used the key with other content. Send new content with a new key. |

Your handler reads its key from `request.idempotency()`.

The endpoint must meet these rules. A manifest that breaks one stops the host; a response with a
secret field stops the plugin:
- It is a `POST`, `PUT`, `PATCH` or `DELETE`. Of a `204` the runtime replays only the status.
- The caller is authenticated (`authentication.mode: required`). An anonymous caller has no key of its own.
- The plugin declares `data.storageId` and requires `PersistenceCapability`. The platform creates
  `<storageId>_endpoint_idempotency` from its own migrations.
- The response holds no field classified `secret` or `credential`, directly or through a `$ref`. The runtime would keep
  it.

The runtime keeps at most 64 KiB of an answer. A larger one fails the call with `platform.unknown` and rolls it back,
so nothing takes effect without an answer to replay. It logs `event=endpoint.idempotency_answer_too_large`.

### Operational endpoints

A platform operational module owns no data, so its handler runs in no unit of work. The record goes with its one write
through an owner's internal contract (root BRX-RS-HOST-020), and both sides declare it:

```yaml
# platform-operational.yaml
idempotency:
  mode: required
  retentionPolicyRef: idempotency-24h
  writeContract: brix.internal.sample-orders.administration
```

```yaml
# the owner's plugin-manifest.yaml
internalContracts:
  provides:
    - contractId: brix.internal.sample-orders.administration
      # contractType, contractVersion, providerId, owner
      replayableWrites:
        - adjustQuantity
```

`replayableWrites` names the contract's methods whose results the runtime may keep, so they must hold no secret or
credential. Each name must be exactly one method of the contract. The owner declares `data.storageId`, requires
`PersistenceCapability`, and gets `<storageId>_endpoint_idempotency`. The endpoint meets the rules above, and the
contract must be one its module requires.

- The write takes the key in the owner's unit of work and keeps the contract's result with the owner's writes. A write
  the owner refuses rolls back and leaves no key.
- Once the handler has answered, the runtime keeps the answer in a short transaction of the owner.
- A later call with the same key and content gets that answer before the handler, as on a plugin's endpoint.
- A call can stop after the owner committed: the platform audit fails, the handler answers after the deadline (504), or
  the host dies. It has no answer yet, so a later call runs the handler again. The contract returns the kept result, the
  owner writes nothing, and the rest of the handler finishes. The answer carries `Idempotent-Replayed: true`, and the
  runtime logs `event=endpoint.idempotency_resumed`.
- If the answer cannot be kept, it still goes back. The runtime logs `event=endpoint.idempotency_answer_not_kept`, and
  a later call goes on as above. An answer over 64 KiB is treated the same way, with
  `event=endpoint.idempotency_answer_too_large`. A contract's result over 64 KiB fails the call and rolls it back.
- A handler makes one such write per call. A second one fails the call with `platform.unknown`. A handler that answers
  without reaching its write logs `event=endpoint.idempotency_key_unused`, and nothing is kept.

Creating the first platform administrator of a fresh install is an operational module's entry too. Its caller is the
short-lived BOOTSTRAP_SETUP session, not a platform administrator:

```yaml
# platform-operational.yaml, POST /api/platform/bootstrap/create-first-admin
authentication:
  mode: required
  policyRef: bootstrap-setup
authorization:
  permissions:
    - bootstrap:create-first-admin
  decision: all
  resourcePolicyRef: granted-scope
tenantContext:
  mode: forbidden
```

- The identity protocol surface opens the session: `POST /bff/bootstrap/session` takes the installation's setup code.
  The browser gets a cookie and a CSRF token, and sends the token as `X-Brix-CSRF` with the call. The session's token
  stays in the BFF, which adds it to this call and to no other.
- The host verifies the session's token before the handler and names the session by its `jti`: that is the handler's
  `caller().principalId()`. The handler hands it to the data owner that opened the session, which checks that it is the session it
  opened last, unused and unexpired.
- `bootstrap-setup` accepts the bootstrap session only, and every other policy refuses it. An operational module may
  declare it under `/api/platform/bootstrap/` with `tenantContext.mode: forbidden`; a host with a plugin that declares
  it does not start.
- The session is the caller the keys belong to. `create-first-admin` replays its answer through the identity owner's
  contract: the same session and key get the first answer. The write spends the session, so another key under it
  writes nothing and is answered 400 `platform-identity.bootstrap_session_invalid`, and once the session has expired
  the runtime answers 401 before it would replay.

## Deadlines and limits

`timeout.policyRef` names the call's deadline (root BRX-RS-MANIFEST-018, RESILIENCE-001):

| Policy | Deadline |
|---|---|
| `endpoint-default` | The host's endpoint deadline, 30 seconds unless the host sets another |
| `interactive-read` | 10 seconds, for a read a person waits for |
| `interactive-write` | 15 seconds, for a write a person waits for |

The host's endpoint deadline also caps the other two. At the deadline the runtime sets the call's cancellation signal,
which the queries it makes see too, and interrupts its thread, which ends what sleeps, waits for a result or waits for a
database connection. The unit of work rolls back, and the caller gets 504 `endpoint.deadline_exceeded`: from the deadline
on, what your handler returns or throws counts no more. A handler that does its work synchronously and returns after the
deadline gets the same: the runtime checks the deadline once more just before the commit.

- **A handler that goes on nevertheless loses its database connections** two seconds after the deadline, as one does that
  is in a long statement, or that waits in a `join()` or for a lock, which no interrupt ends. The statement is cancelled,
  the rows the call has locked are free again, and nothing that it still does with the database succeeds. Its thread is
  not free: the caller waits, and one of the endpoint's permits stays taken, until your handler returns. The host logs
  `event=call.thread_stuck` with the thread's stack, and only a repair of the plugin and a restart of the host end it. So
  never wait without a time limit: the plugin's [architecture test](testing.md#standard-architecture-rules) refuses it.
- **When it was the database's doing, the answer is 503** `persistence.unavailable`: your handler had not begun, its last
  wait for a connection got none, or the database did not even react when the statement was cancelled. Nothing of the
  call's own unit of work is kept, so the call may be sent again. What your handler had another module write before may be
  there, so send it with the same [`Idempotency-Key`](#repeating-a-call) then.
- **A commit under way is not disturbed.** When the database answers it, that counts, after the deadline too. When it has
  not five seconds after the deadline, the caller gets 503 `persistence.unavailable`, and nobody knows whether the call's
  writes were kept: a repeat with the same [`Idempotency-Key`](#repeating-a-call) finds out.

The deadline covers everything the call does, through whichever module. A query, or another module's internal contract,
works in a transaction of its own, which gets no more time than the call has left. (The database counts whole seconds,
so a statement may end up to two seconds late.) Once the time is up, no unit of work begins in the call and none
commits, no command is written and no event is sent, so a handler that goes on after its caller has given up changes
nothing in the database any more. Only the platform's audit record of a call has time of its own, two seconds: a call
that ran out of time is just the one to write down.

An operational module's handler runs in no unit of work. Its writes go through owners' internal contracts, each in the
owner's own transaction, which ends at the deadline too. Its 504 therefore leaves the outcome open: a repeat with the
same `Idempotency-Key` gets the kept result.

Each endpoint runs at most 64 calls at once unless the host sets another limit. One more is answered 503
`endpoint.rejected` at once, before your handler runs; other endpoints are not affected. Quotas per tenant or per
caller belong to the entry gateway, not to the runtime.

**One endpoint cannot have all database connections.** A call begins only while its endpoint has less than a quarter of
those the host has for new work, and its plugin's endpoints, messages and tasks together less than half: 4 and 8 with a
pool of 20 ([Connections](queries.md#host-settings)). A call that has none and needs one while they are taken waits a
second at most, and then gets 503 `persistence.unavailable`. So a slow endpoint holds up its own callers, and not those of
other plugins. Four connections are plenty for short calls: at 20 ms each they serve 200 a second. At a second each they
serve four.

- A call keeps its connection from its first statement to its end, so do slow work before that, or give it to a
  [command](events-and-commands.md) or a [task](tasks.md). On an endpoint with an [`Idempotency-Key`](#repeating-a-call)
  the first statement is the runtime's: it takes the key before your handler runs.
- Hold no lock of your own, in Java or in Redis, when you ask for the first connection. The calls that have the
  connections may be waiting for that lock.

## Writing the handler

A handler implements `EndpointHandler<I, O>`: it takes the request as `I` and answers with `O`.

```java title="sample-orders-server: PlaceOrder.java"
final class PlaceOrder implements EndpointHandler<PlaceOrderRequest, PlacedOrder> {

    private final OrderPlacement orders;

    PlaceOrder(OrderPlacement orders) {
        this.orders = Objects.requireNonNull(orders, "orders must not be null");
    }

    @Override
    public CompletionStage<PlacedOrder> handle(EndpointInvocation<PlaceOrderRequest> request) {
        long tenantId = Long.parseLong(request.scope().tenantId().orElseThrow());
        try {
            SampleOrder order = orders.place(tenantId, request.body());
            return CompletableFuture.completedFuture(new PlacedOrder(String.valueOf(order.getId()), order.version()));
        } catch (InvalidOrderException invalid) {
            throw new SampleOrdersException(SampleOrdersException.Code.ORDER_INVALID);
        }
    }
}
```

- `I` and `O` are records in your api artifact, as the schemas describe them. A path variable is a property of `I`:
  `ShowOrder` takes `FindOrderRequest(orderId)` for `GET /api/sample-orders/orders/{orderId}`.
- Query parameters and path variables arrive typed as the request schema's properties say: integers, numbers,
  booleans and arrays of them. A query parameter whose schema property is an array may repeat.
- Numbers arrive as the client wrote them. A decimal keeps every digit: `12345678901234567.89` reads into a
  `BigDecimal` as it is, never rounded to a `double`. Take amounts as `BigDecimal`, or as whole minor units such as
  cents. An `integer` property refuses `2.0000000000000001`, and `multipleOf` checks the digits sent. A number whose
  exponent would make it longer, written out, than the host's parser takes one (1000 digits by default), such as
  `1e5000`, breaks the rule `type`. So does the first one that has the exponents of a request stand for more than
  1,048,576 zeros in all.
- Text is what PostgreSQL can store. A string with the character U+0000, or with half of a surrogate pair, breaks the
  rule `type` wherever the request has it: in the body, a query parameter or a path variable. A member name with one
  breaks the rule `propertyNames`, at the object that has it. A whole pair, such as an emoji, is text.
- In a request schema's `pattern`, `\s` is ECMA-262's white space, as JSON Schema says: tab, vertical tab, form feed,
  U+FEFF, every Unicode space separator (such as the space, U+00A0 and U+3000 IDEOGRAPHIC SPACE) and the line
  terminators LF, CR, U+2028 and U+2029. `\S` is any other character, so `"pattern": "\\S"` refuses a name of
  full-width spaces with the rule `pattern`.
- A schema leaves the host one way to read a request. In a `pattern` such as `^\S+@\S+\.\S+$` two parts take the same
  characters, so the host tries every way to divide a long value between them, also where a `maxLength` refuses it;
  `^[^\s@]+@[^\s@]+$` reads the value once. Where two choices of a `oneOf` or an `anyOf` take the same member and lead back
  to it, each level of a request doubles the ways. The host tries until the call's deadline, answers 504, and the log
  says where in the schema it was and for how long (`event=endpoint.schema_slow`, `took_ms`).
- Write the handler as a class that names `I`, in its `implements` clause or through a superclass or an interface:
  the runtime reads the request into it. Name `Void` for a request without parameters, and `JsonNode` or `ObjectNode`
  to take the checked request object itself. A lambda or a method reference names no `I`, and neither does `Object`:
  the runtime does not start such a handler.
- The tenant and the caller are the ones the runtime verified: `scope()`, `caller()`, `access()`. Never take them from
  the request.
- Do the work synchronously and return a completed stage, or return a stage that completes later. The runtime commits
  your unit of work when it completes in time, and rolls back when it completes exceptionally or after the deadline.
- Long work checks `request.cancellation().isCancelled()`: the runtime sets it at the deadline, and interrupts the
  thread. When you catch an `InterruptedException`, end the work.
- You read the request through `body()` alone. The path, the query and the headers as they were sent are not there: the
  runtime hands you what it checked and verified instead, typed. The user is in `caller()`, the tenant in `scope()`,
  the trace in `trace()` and the caller's address in `callerAddress()`; `allowedActions()` says what an identity token
  allows. A query's invocation names its caller, tenant and trace in the same way. The query parameters of a `POST`,
  `PUT` or `PATCH` are not part of its request, and you do not see them: put what you need in the body or the path. A
  one-time token, such as an invitation's, is a field of the request like any other: hand it to the token's data owner,
  who verifies and spends it.

### Failures

A handler never chooses an HTTP status. It throws a `BrixException` whose code names its category, and the runtime
answers with the category's status:

```java title="sample-orders-server: SampleOrdersException.java (excerpt)"
enum Code implements ErrorCode {
    ORDER_INVALID("sample-orders.order_invalid", ErrorCategory.INVALID),
    ORDER_NOT_FOUND("sample-orders.order_not_found", ErrorCategory.NOT_FOUND);
    // wireCode() and category() return the two values
}
```

| `ErrorCategory` | Status |
|---|---|
| `INVALID` | 400 |
| `DENIED` | 403 |
| `NOT_FOUND` | 404 |
| `CONFLICT` | 409 |
| `ABORTED` | 409 |
| `UNAVAILABLE` | 503 |
| `DEADLINE_EXCEEDED` | 504 |
| `INTERNAL` (a code that names no category) | 500 |

The body is `{"errorCode": ..., "message": ..., "traceId": ...}`: the wire code twice, and the id of the call's
trace, which support can look up (root BRX-RS-ERROR-013). Never a stack trace, SQL or another tenant's data. Declare
the category of every code a caller can cause.

`CONFLICT` and `ABORTED` both answer 409. `CONFLICT` says the same request fails again until the state changes, as
with a duplicate. `ABORTED` says a concurrent change got in the way, such as another write to the same row first, so
the same request may succeed when tried again. The code tells a caller which it is.

A persistence failure answers at the status of its code's category:

| Code | Status | When |
|---|---|---|
| `persistence.unique_constraint_violation` | 409 | A unique constraint refused the write: a duplicate |
| `persistence.optimistic_lock_conflict`, `persistence.lock_timeout` | 409 | Another write to the same row came first, or two calls waited for each other's rows and the database ended this one: try again |
| `persistence.entity_not_found` | 404 | An entity the call names does not exist |
| `persistence.unavailable` | 503 | The database cannot be reached, gave no connection or did not answer in time. If it was the commit that got no answer, the writes may be there |
| `persistence.timeout` | 504 | A statement or a unit of work ran past a limit of its own before the call's deadline. From that on the answer is `endpoint.deadline_exceeded`, also when the call waited for a row that another one had locked |
| `persistence.data_integrity_violation` | 500 | Another constraint refused the write: a foreign key, a not-null or a check; or a row that the platform writes for you is there already, as when you publish one event twice. The platform cannot tell a caller's mistake from a handler that did not check its input: check first and throw a code of your own |
| `persistence.unit_of_work_missing`, `persistence.read_only_violation`, `persistence.tenant_scope_required`, `persistence.tenant_scope_violation`, `persistence.repository_rejected`, `persistence.failure` | 500 | A defect of the plugin or the platform |

A call's writes reach the database when its unit of work commits, after the handler returned, so a constraint that
refuses one answers then.

A failure of a command, a query, an event publish, a notification or the policy audit that the handler lets out answers
at the status of its code's category too. Three codes that mix causes answer by the cause the runtime recorded, while
the code stays the same. All of this holds until the call's deadline: from that on the caller gets
`endpoint.deadline_exceeded` or `persistence.unavailable`, whatever the handler lets out
([Deadlines and limits](#deadlines-and-limits)).

| Code | Status | When |
|---|---|---|
| `command.access_denied`, `query.access_denied` | 403 | The user the plugin acts for lacks the permission the owner or the provider asks for |
| `command.provider_missing`, `query.provider_missing` | 503 | No plugin on this host provides the command or the query, or its provider stopped |
| `query.rejected`, `query.circuit_open` | 503 | The query was not admitted, or its breaker is open |
| `notification.delivery.failed` | 503 | The mail server refused the message, failed or did not answer in time; nothing of the call is kept |
| `query.deadline_exceeded` | 504 | The query did not answer before the deadline |
| `query.provider_failed` | 503 | The provider's database was out of reach, or a lock it needed was not free in time; the call may be tried again |
| `query.provider_failed` | 500, as `platform.unknown` | The provider failed otherwise; the cause is only in the log |
| `command.outbox_append_failed`, `audit.policy_use_write_failed` | 503 or 504 | The database was out of reach for the command's outbox row or the policy audit record (503), or the write ran out of time (504); any other cause answers 500 |
| `command.invalid`, `command.undeclared`, `command.no_active_transaction`, `command.tenant_unreached`, `command.outbox_append_failed`, `query.invalid_request`, `query.serialization_failed`, `event.invalid`, `event.undeclared`, `event.no_active_transaction`, `event.tenant_unreached`, `event.payload_invalid`, `notification.request.invalid`, `notification.template.not_found`, `notification.template.invalid`, `audit.policy_use_write_failed` | 500 | A defect of the plugin or the platform, such as a request the plugin built wrong. The caller cannot fix it: check the input first and throw a code of your own |

The runtime's own answers:

| Code | Status | When |
|---|---|---|
| `endpoint.invalid_request` | 400 | The request breaks its schema, has a number too long written out or text PostgreSQL cannot store, its body is not JSON text or has bytes that the charset its `Content-Type` names does not have (US-ASCII is read as UTF-8), or its query cannot be read, such as `?a=%zz`. The body lists `violations`, each a `path` and a `rule`, never a value, and each once: those of the first 200 errors, and fewer when their paths are very long. A `path` names only what the schema declares: a member name it does not declare, such as a map's key, is written `*`. A body that is not JSON text has one violation, path `$`, rule `json`, and a query that cannot be read one, path `$`, rule `query`. |
| `endpoint.request_too_large` | 413 | The body is longer than the host takes, 1 MiB unless it sets another limit, or than the endpoint does, see [Host settings](#host-settings-and-meters). Keep large content in `FileStorageCapability` and send its path. |
| `endpoint.request_timeout` | 408 | The body did not arrive in the time the host waits for it, 30 s in all unless it sets another time. The handler did not run; the call may be sent again. |
| `endpoint.rejected` | 503 | The endpoint already runs as many calls as the host allows |
| `endpoint.deadline_exceeded` | 504 | The handler did not answer before the deadline, or answered after it; its unit of work rolls back. Or a large body did not get its turn before the deadline, see [Host settings](#host-settings-and-meters), or the check of the request against its schema had not ended by then, and the handler did not run |
| `endpoint.idempotency_key_required`, `endpoint.idempotency_in_progress`, `endpoint.idempotency_conflict` | 400, 409, 422 | See [Repeating a call](#repeating-a-call) |
| `platform.unknown` | 500 | Anything else, such as a response that breaks its schema or an unexpected exception. The cause is only in the log. |

A call first has to pass the access checks, then its request is checked (root BRX-RS-MANIFEST-022, 3.4.0):

| Code | Status | When |
|---|---|---|
| `endpoint.authentication_required` | 401 | The entry requires a verified caller and the call has none: no token, or one the host could not verify |
| `auth.step_up_required` | 401 | The entry asks for [a recent proof of who it is](#a-recent-proof-of-who-it-is), and the caller's is too long ago, or is of another kind |
| `endpoint.authentication_unavailable` | 503 | The call has a token that the host cannot check now, as its database is out of reach or too slow. The caller may well be signed in: try again, and do not ask them to sign in. The host answers it before it looks up the entry, also one that needs no caller, and `brix.endpoint.calls` does not count it |
| `endpoint.token_not_accepted`, `endpoint.tenant_context_forbidden`, `endpoint.tenant_context_required`, `endpoint.permission_denied` | 403 | The entry does not take the caller's token, its tenant context does not fit the entry, or it lacks a permission the manifest names |

Before 3.3.0 these codes were written in capitals, such as `ENDPOINT_AUTHENTICATION_REQUIRED`; the
[changelog](../migration/changelog.md) lists each old code with its new one. The status of each is the same.

A refused call gets one of these whatever its request, and its body has no `violations`: a caller without a token
learns nothing about the fields an entry takes. A client signs in first; then it is told what its request breaks. An
anonymous entry checks no caller, only the tenant context, so a request that breaks its schema gets
`endpoint.invalid_request` as before. A body of another content type than JSON, YAML, a form or an upload among them,
is not read. Once the call has passed the access checks too, a `POST`, `PUT` or `PATCH` that brings one is answered 415
Unsupported Media Type by the host; any other method goes on as if it had brought none.

## Traces

A caller over HTTP is an untrusted upstream, so each call starts a new trace (root BRX-RS-OTEL-002, OTEL-004). A
well-formed `traceparent` from the caller is linked to the call's server span, never its parent; `tracestate` and
`x-trace-id` are not used. The queries, commands and events your handler sends carry the call's trace, and so do the
log lines written during the call (`traceparent` and `traceId` in the logging context).

With the OpenTelemetry adapter, the server span is named after the method and the route template, such as
`GET /api/sample-orders/orders/{orderId}`. It carries `http.request.method`, `http.route`, `brix.endpoint.module`,
`brix.endpoint.id` and `http.response.status_code`; a 5xx answer marks it as an error.

## Host settings and meters

| Setting | Default |
|---|---|
| `brix.runtime-shell.endpoint-deadline-millis` | `30000`: the deadline of `endpoint-default`, and the cap on the others |
| `brix.runtime-shell.endpoints.interactive-read` | `PT10S` |
| `brix.runtime-shell.endpoints.interactive-write` | `PT15S` |
| `brix.runtime-shell.endpoints.concurrency` | `64` calls at once, for each endpoint |
| `brix.runtime-shell.endpoints.platform-step-up` | `PT5M`: how long a platform administrator's passkey counts as [a recent proof](#a-recent-proof-of-who-it-is); 1 minute at least |
| `brix.runtime-shell.endpoints.staff-step-up` | `PT15M`: how long the password and the code of a tenant's staff count as one; 1 minute at least |
| `brix.runtime-shell.max-request-body-size` | `1MB` for a request body that the host reads as a stream, see below |
| `brix.runtime-shell.request-body-timeout` | `30s` that the host waits for a request body in all, see below |
| `brix.runtime-shell.trusted-proxies` | none: the proxies whose word the host takes for a caller's address, see [Behind a Proxy](./deployment.md#behind-a-proxy) |
| `brix.runtime-shell.operators` | none: who may change something through the management port, see [Who May Change Something](./deployment.md#who-may-change-something) |

A deadline longer than the endpoint deadline stops the host.

The limit on a body holds for whatever reads it as a stream on the host's port: the runtime for an endpoint, a Spring
controller, and, on a host that turns it on, Spring's filter for forms sent with `PUT`, `PATCH` or `DELETE`. The host
reads at most the limit and one byte more, and nothing at all when the request announces a longer body in its
`Content-Length`.

An endpoint has two limits of its own. One that serves callers nobody has verified, whose `authentication.mode` is
`anonymous`, takes 16 KiB: its requests are a few short fields. And no endpoint takes JSON of more than 100,000 tokens;
each name, each value, and the start and the end of each object and array is one. Such a body is answered 413 with
`endpoint.request_too_large`. The hosted sign-in of the identity provider takes 16 KiB of JSON too.

Bodies longer than 16 KiB take turns: the host reads and checks as many of them at once as it has processors, and the
others wait, no longer than their deadline. A body has all arrived before it takes its turn, so a slow caller keeps no
other waiting, and a shorter body waits for no turn at all.

The host's mapper makes the names in a text anew each time, where Jackson keeps those it has read for the next time:
they are the callers' to choose. A `JsonMapper` that the host defines itself takes the place of Spring Boot's; make it
from the `JsonMapper.Builder` that Spring Boot has as a bean, so that it does the same.

The time the host waits for a body has a limit too, 30 s in all unless `brix.runtime-shell.request-body-timeout` says
otherwise. Only the time its reads wait for the next bytes counts, not the time the host spends on what has come; over a
slow link that waiting is most of the time a body takes, so set it longer if your clients send large bodies over slow
links. A time too long to count in nanoseconds, some 292 years, is no limit. Once the reads have waited that long and
the body has not all come, the next read fails: an endpoint answers 408 with `endpoint.request_timeout`,
and a Spring controller 408 with `PLATFORM-V-003`. Tomcat waits for the next bytes of a body no longer than that time,
nor than its `server.tomcat.connection-timeout`, and answers 408 itself, through the host's error page, when they do
not come.

After a call the host reads and drops what is left of the body, so that a caller that sends all of its body before it
reads the answer can read it: up to `server.tomcat.max-swallow-size`, 2 MiB by default, and only while the time lasts.
The end of the answer goes out after that. The servlet container then reads once more at most, and closes the
connection, as it does after any answer it sent before the body had all been read. So a body with a `Content-Length`
that comes slowly keeps the request's thread for three times that time at most, whether or not the call reads it: the
time, one last wait that began just before the time was up, and the one more read after the answer; while Tomcat ends a
wait that ran out, it can hold a second thread for it. A body sent in chunks can keep the thread longer, since Tomcat
reads the size line of a chunk within one read and waits for each of its bytes. So the host takes no chunk extensions
and no trailer fields, and one read waits for 15 bytes at most; a call whose body comes in chunks a byte at a time
still keeps a thread for up to about a quarter of an hour at the defaults. Tomcat answers a body with chunk extensions
or trailer fields 400 through the host's error page, as it answers any body it cannot read, and the endpoint's handler
does not run. A call that reads its body without waiting, through a `ReadListener`, is limited only by Tomcat's wait
for the next bytes and by its asynchronous timeout, and one that goes on asynchronously drops nothing; the servlet
container closes its connection when its body has not all been read.

A Spring controller answers 413 with `PLATFORM-V-002` through the platform's `GlobalExceptionHandler`, which the common
starter adds to every web host, whether it takes the body with `@RequestBody` or reads the stream itself; without that
handler Spring answers 400 for a body taken with `@RequestBody`, and 413 for one the controller reads itself.

No form and no upload is read before an endpoint's access checks. The endpoints take JSON only, so the runtime turns
two of Spring Boot's defaults off that read them for whoever calls:

| Setting | Default | What `true` does |
|---|---|---|
| `spring.servlet.multipart.enabled` | `false` | Multipart bodies are taken, up to the `spring.servlet.multipart` limits, and parsed once a controller asks for the parts, or anything for a parameter. With `spring.servlet.multipart.resolve-lazily=false` they are parsed before a controller is looked for, whoever calls |
| `spring.mvc.formcontent.filter.enabled` | `false` | Spring's filter parses every form sent with `PUT`, `PATCH` or `DELETE`, whoever calls, and answers 413 or 408, without an error code, for one that is longer than the limit or late |

Turn one on only for a controller of the host's own that needs it, in the host's configuration files, its environment
or its arguments. A controller that takes an upload fails without it, and the host answers its calls 500. The servlet
container reads a form sent with `POST` itself, up to `server.tomcat.max-http-form-post-size`, `64KB` unless the host
sets another, once something asks for a parameter. The runtime asks for none: it takes an endpoint's query from the
request's address. So an endpoint refuses a caller without waiting for the form it announced; a filter of your own that
asks for a parameter takes that away. The identity provider's pages and protocol entries, on a host that has them, are
no endpoints: clients send forms there, and the sign-in asks for parameters, so a form that anyone sends to them is
read, and an upload too on a host that takes uploads. The host waits for those bodies no longer than for any other:
once the time is up, Tomcat answers a multipart body 408 itself, through the host's error page, when it read it for the
parts, and 400 when it read it for a parameter; it closes the connection of a form without an answer, as it does when
its own wait for the next bytes ends. A controller that then asks for the parts or the parameters fails with the same
end of the wait, which the platform's handler logs as a warning, not as an error. The host logs
`event=request.body_timeout` once for each request whose body it stopped waiting for on the request's own thread; a
call that went on asynchronously and reads its body late fails the same way, and only the platform's handler logs it,
as a request not readable.

The platform's handler answers a multipart body 413 with `PLATFORM-V-002` when it is longer than the
`spring.servlet.multipart` limits, or has more parts, a longer head of a part or more in its fields than Tomcat takes
(`server.tomcat.max-part-count`, `server.tomcat.max-part-header-size`, `server.tomcat.max-http-form-post-size`), and
400 with `PLATFORM-V-001` when it is broken. It answers a controller's call the same way when the controller asks for a
parameter and the query, or the form sent with `POST`, is broken. It logs a warning for each, which names the type of
what failed. When it is the host that cannot keep the parts, because its disk is full for example, the answer is 500
and the log has the error.

A management port of the host's own waits as long as this one, and takes 16 KiB at most. It answers a body that is too
long 413 with the platform's handler and 400 without it, and one that is late 408. A management endpoint on the host's
own port, such as a health group that has a path there for the platform's probes, takes 16 KiB too and answers 413.

A gateway in front of the host has a limit of its own, 1 MiB in nginx: raise both together, and have it receive the
whole body before it passes a request on, as [A Slow Caller](deployment.md#a-slow-caller) says.

| Meter | What |
|---|---|
| `brix.endpoint.calls` | Calls and how long the runtime took to answer, by `module`, `endpoint` and `outcome`: `ok`, `replayed`, `invalid`, `denied`, `step_up_required`, `not_found`, `conflict`, `rejected`, `unavailable`, `deadline_exceeded` or `failed` |
| `brix.endpoint.in_flight` | Calls whose handler is running, by `module` and `endpoint` |
| `brix.call.taken_back` | Calls of endpoints and queries whose database connections were taken back after their deadline, by `module`, `kind` (`http`, `query`; `audit` for an audit record, `admission` for the check of a token) and `entry` |
| `brix.call.threads.stuck` | Threads that have not come back from such a call, by the same labels: see [A Handler That Does Not Return](deployment.md#a-handler-that-does-not-return) |

## Lists

A list endpoint takes `page` (from 1), `size` (1 to 100) and `sort` (`<property>` or `<property>,desc`) as query
parameters, and answers `{items, page, size, total}`:

```json title="list-orders-request (excerpt)"
"page": { "type": "integer", "minimum": 1 },
"size": { "type": "integer", "minimum": 1, "maximum": 100 },
"sort": { "type": "array", "maxItems": 2, "items": { "type": "string", "enum": ["placedAt", "placedAt,desc"] } }
```

```java
PageRequest page = PageRequest.of(request.body().page(), request.body().size(), request.body().sort());
List<OrderSummary> items = orders.list(tenantId, page.offset(), page.size(), page.sort());
return CompletableFuture.completedFuture(Page.of(page, items, orders.count(tenantId)));
```

The schema's `enum` lists the sort orders your query supports, so a caller cannot sort by a column you did not index.
`PageRequest` and `Page` are in `io.runtime.sdk.page`.

## Testing

| Level | How |
|---|---|
| Handler | A plain unit test: build an `EndpointInvocation` with the typed body and call `handle`. |
| Contract | The dispatcher checks requests and responses against the schemas. The end-to-end test covers a request that breaks one. |
| End to end | Start your plugins in a host made of configuration, as `sample-e2e` does, and call the endpoints over HTTP. |

## What an endpoint needs to start

The runtime starts an endpoint only when its handler's class names the `I` of `EndpointHandler<I, O>`, and its request
and response schemas, with every schema they refer to, are on the plugin's class path, the response schema of an
endpoint that answers `204` too: an empty one, as every answer without a body names. A plugin that lacks one of these,
or that binds a lambda, does not start, and the message names the endpoint.

A handler written before 3.3.0, whose `handle` took what the host had read and returned the answer itself, does not
compile any more: name the request's type as `I`, take an `EndpointInvocation<I>`, return a completed stage, and let
the manifest's `response.status` say the status. Build the plugin with this SDK. One built with an earlier SDK starts
with such a handler, and every call to it fails.

A handler that chose its own status with `EndpointHandlingException` throws a `BrixException` whose code declares its
category instead, as [Failures](#failures) shows; the exception is deprecated since 3.3.0 and removed in 4.0.0.

A platform operational module's endpoints follow the same rules. Its `platform-operational.yaml` declares
`request.schemaRef`, `response.schemaRef` and `response.status` as a plugin manifest does, and
`OperationalBootstrapContext` binds factories of the same `EndpointHandler`.
