---
id: external-services
title: Calling external services
sidebar_label: External services
sidebar_position: 6
---

# Calling external services

This chapter is for plugin authors. It shows how a plugin calls a service outside the platform, such as a payment
provider or a public key endpoint, with `ExternalHttpCapability`. A plugin uses no HTTP client library of its own.

Other plugins are not external services. A plugin reaches them by typed queries, commands and events; the runtime
refuses an external service whose address is this host (root BRX-RS-ERROR-014, A-11).

## Declaring a service

```yaml title="META-INF/brix/plugin-manifest.yaml"
capabilities:
  required:
    - id: io.runtime.sdk.capability.ExternalHttpCapability
      version: ">=3.2.0 <4.0.0"
externalServices:
  - id: google-oauth-jwks
    baseUrlRef: google-oauth-jwks
    authPolicyRef: none
    timeoutPolicyRef: external-default
    retryPolicyRef: external-idempotent-retry
    concurrencyPolicyRef: external-standard
```

- `id` is the name your code calls the service by.
- `baseUrlRef` names the host's directory entry that gives the address. The host sets it:

  ```yaml title="host application.yml"
  brix:
    external-services:
      google-oauth-jwks:
        base-url: https://www.googleapis.com
  ```

  Under the `prod` and `production` profiles an address must be `https`. A path in the address is the prefix of
  every request path.
- `authPolicyRef` is `none` in this release: the runtime adds no credentials.

| Policy | Meaning |
|---|---|
| `external-default` | The host's external call timeout, 5 seconds unless the host sets another. A call made while handling an endpoint, a query, a command, an event or a task also ends at that call's deadline. |
| `external-no-retry` | A failed call is not sent again. |
| `external-idempotent-retry` | A `GET`, `HEAD`, `PUT` or `DELETE` that gets no answer, or answers 502, 503 or 504, is sent again: up to 3 attempts, 100 ms apart and doubling, while the deadline allows. |
| `external-standard` | Your plugin makes at most 16 calls to the service at once; one more fails at once. |

A service names all its policies: with another name or a missing one the host does not start. An address that resolves
to this host stops the plugin.

## Where a plugin may call

A handler of a plugin that has tables runs in a unit of work: an endpoint's, a query's, a command's and an event's. A
call from there is refused with `external_http.in_unit_of_work` before anything is sent (root BRX-RS-DATA-048), for two
reasons. The unit of work holds a database connection, and a slow service would hold it for as long as it takes. And what
the call changed outside stays when the unit of work is rolled back.

- To ask a service something, such as today's exchange rates, declare a [task](./tasks.md) with `transaction: none`. It
  calls out, and keeps the answer in a unit of work of its own (`persistence.unitOfWork().required(...)`), where your
  handlers read it.
- To change something outside, such as a payment, first record it in the handler's unit of work and submit a command with
  it. The command's step that calls out before its own unit of work opens comes with the first plugin that needs it: say
  so before you write that plugin.
- A plugin without tables has no unit of work of its own, so its handlers may ask a service themselves. A query that
  another plugin's handler makes still runs inside that one's unit of work, and there the call is refused.

Until that step of a command is there, no plugin changes anything outside, neither from a task nor from a handler of a
plugin without tables. A call only asks when the service does nothing more if the same call comes again. The method does
not tell, for many services take a `POST` for a question, so the runtime cannot refuse the others. Such a call may have
done its work although no answer came, or the host may stop before the answer is kept. Then nobody knows of it, and
whoever makes it again pays twice.

## Making a call

```java
ExternalHttpCapability externalHttp = context.require(ExternalHttpCapability.class);

ExternalHttpResponse keys = externalHttp.service("google-oauth-jwks")
    .send(ExternalHttpRequest.get("/oauth2/v3/certs"));
if (keys.successful()) {
    parse(keys.text());
}
```

- A request names a path within the service, query parameters, headers and a body. It names no host, no `..`
  segment, and no `Authorization`, `Cookie`, `Host`, trace or connection header.
- An answer with any status is a response; read `status()`. Redirects are not followed: a 3xx comes back as it is.
- The call carries the trace of the call your plugin is handling.
- Inside a query's provider only `GET` and `HEAD` go out: a query has no side effects (root BRX-RS-MESSAGE-002).

A call that gets no answer throws `BrixExternalHttpException`:

| Code | When |
|---|---|
| `external_http.in_unit_of_work` | The call was made inside a unit of work (see above); nothing was sent |
| `external_http.undeclared_service` | Your manifest does not declare the service, or the host's directory has no address for it |
| `external_http.target_forbidden` | The address resolves to this host, a loopback, link-local or multicast address, or a name the host lists as its own |
| `external_http.deadline_exceeded` | No answer before the deadline. The service may have done what you asked |
| `external_http.circuit_open` | Calls to the service failed so often that the runtime does not try for 30 seconds. When that stopped a retry, an earlier attempt may have done what you asked |
| `external_http.rejected` | Your plugin already makes as many calls to the service as the host allows |
| `external_http.failed` | The connection or the exchange failed, or the answer was larger than the host allows. The service may have done what you asked |

## Host settings and meters

| Setting | Default |
|---|---|
| `brix.external-services.<baseUrlRef>.base-url` | none: the service's calls fail until it is set |
| `brix.external-http.timeout` | `PT5S` |
| `brix.external-http.concurrency` | `16` calls at once, per plugin and service |
| `brix.external-http.attempts` | `3` |
| `brix.external-http.backoff` | `PT0.1S` |
| `brix.external-http.max-response-bytes` | `1048576` |
| `brix.external-http.self-addresses` | none: names or addresses the host is reached at from outside, such as its public address behind a proxy |

| Meter | What |
|---|---|
| `brix.external_http.calls` | Calls and how long they took, retries included, by `module`, `service` and `outcome` (`2xx` to `5xx`, or the failure) |

With the OpenTelemetry adapter, each attempt is a CLIENT span named after the method and the service, with the
server's address and port but not the path or the query.
