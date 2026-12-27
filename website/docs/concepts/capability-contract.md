---
id: capability-contract
title: Capability Contract
sidebar_label: Capability Contract
sidebar_position: 2
---

# Capability Contract

**Capability Contracts** are the interfaces that plugins depend on. They define WHAT your plugin can do, while adapters define HOW it's done.

## Core Principle

:::warning Design Constraint #2
> Plugins depend ONLY on Runtime Capability Contracts.
> 
> No Kafka, Redis, HTTP client, or database driver imports in plugin code.
:::

## Available Capabilities

### EventBusCapability

Publishes the plugin's integration events. Subscriptions are not made through this interface: a subscriber declares
them in its manifest and binds an `EventHandler`. See [Events and Commands](../guides/events-and-commands.md).

```java
public interface EventBusCapability {

    /**
     * Publishes an integration event the plugin declares under events.publishes. CRITICAL and STANDARD events go
     * to the plugin's outbox in its current unit of work; BEST_EFFORT events are sent after it commits.
     */
    void publishIntegration(IntegrationEvent event);
}
```

**Usage** (from the `sample-orders` plugin):

```java
// In configure(...): the runtime creates the handler once the plugin has started.
bootstrap.bindEndpointHandlerFactory(PLACE_ORDER, context -> new PlaceOrder(new OrderPlacement(
    context.require(PersistenceCapability.class),
    context.require(EventBusCapability.class),
    context.require(IdGeneratorCapability.class),
    Clock.systemUTC())));

// In OrderPlacement, the plugin's domain service: the order and its events commit together.
return persistence.unitOfWork().required(() -> {
    SampleOrder placed = SampleOrder.place(Long.parseLong(ids.generate()), tenantId, request.sku(),
        request.quantity(), OffsetDateTime.now(clock));
    persistence.repository(SampleOrderRepository.class).save(placed);
    events.publishIntegration(new SampleOrderPlaced(placed));
    events.publishIntegration(new SampleOrderActivity(placed, "placed"));
    return placed;
});
```

**Implementations:** each plugin gets an owner outbox bus from the persistence adapter. The host's relay delivers
outbox messages over Kafka, the transport of every host. An in-process transport exists only as a test double for
automated tests, in the `runtime-orchestrator` test jar.

---

### CommandCapability

Asks the one plugin that provides a command to change its data. The command is written to the sender's outbox in its
unit of work, and the provider applies it once per business key of the sender and tenant.

```java
public interface CommandCapability {

    /** The client of a command the plugin declares under commands.consumes, from the owner's generated type. */
    <C> CommandClient<C> client(CommandType<C> type);
}
```

**Usage:**

```java
CommandClient<CancelOrder> cancellations = context.require(CommandCapability.class)
    .client(SampleOrdersCommands.CANCEL_ORDER);
// inside a unit of work of the sending plugin; the tenant is the current call's
CommandSubmission submission = cancellations.submit(
    CancelOrder.builder().orderId(orderId).reason(CancelOrder.Reason.SHIPPING_REFUSED).build(), orderId);
// submission.durableReceipt() completes once the command is durably queued (QUEUED), not when it is handled. That is
// after this unit of work commits, so do not wait for it here: the wait would fail.

// Later, by its id: whether the provider ran it, took it as a duplicate, or parked it. Only this plugin, in this
// tenant, reads it; anything else is UNKNOWN.
CommandStatus status = cancellations.status(submission.commandId());
```

See [Commands](../guides/events-and-commands.md#commands).

---

### StateStoreCapability

Values under a key, for as long as you say: a draft, a one-time ticket, an answer worth keeping for a minute. Every
instance of the host sees them. What must not be lost belongs in the plugin's own tables.

```java
public interface StateStoreCapability {

    <T> Optional<T> get(String key, Class<T> type);

    /** Keeps the value for the given time. */
    void put(String key, Object value, Duration ttl);

    /** Keeps the value until it is removed. */
    void put(String key, Object value);

    void remove(String key);

    boolean exists(String key);

    /** Keeps the value only if the key has none, and says whether it did. */
    default boolean putIfAbsent(String key, Object value, Duration ttl) { ... }

    /** Reads the value and removes it, for something that may be used once. */
    default <T> Optional<T> getAndRemove(String key, Class<T> type) { ... }
}
```

**Usage:**

```java
StateStoreCapability state = context.require(StateStoreCapability.class);

String key = "draft:" + userId;
state.put(key, draft, Duration.ofMinutes(30));
Optional<Draft> kept = state.get(key, Draft.class);
```

A key is your plugin's own, within the tenant of the call: the runtime puts the tenant and the plugin before it
(multi-tenant T-14). So a value is never another tenant's or another plugin's, and the key names neither. A call for no
tenant, such as a task's or an anonymous caller's, has keys of its own: what it keeps for a tenant, it keeps under a
key that names the tenant. At the plugin's start, in `health()` or in a thread of its own there is no call, and every
operation fails.

The same holds for the names of locks (`LockCapability`): none holds for all tenants, and a task's lock is another than a
tenant's under the same key. It holds for the paths of files (`FileStorageCapability`) too, with one difference: a path is
the same for every plugin of the tenant, so that an event can carry it. It starts with your plugin's ID, as in
`my-plugin/reports/7.pdf`: your plugin writes and deletes only there, and reads the files of others.

**Implementation:** `infra-adapter-redis`, which keeps the values as JSON in Redis. There `putIfAbsent` and
`getAndRemove` are one step each: of several callers at once, one succeeds.

---

### HttpCapability

The front end's HTTP client, for this host's own API. A backend plugin calls out through `ExternalHttpCapability`, to
the services its manifest declares (see [External Services](../guides/external-services.md)).

```typescript
interface HttpCapability {
  get<T>(url: string, params?: Record<string, unknown>): Promise<T>;
  post<T>(url: string, data?: unknown): Promise<T>;
  put<T>(url: string, data?: unknown): Promise<T>;
  patch<T>(url: string, data?: unknown): Promise<T>;
  delete<T>(url: string): Promise<T>;
  request<T>(config: HttpRequestConfig): Promise<HttpResponse<T>>; // with the status and the headers
}
```

**Usage:**

```typescript
import { useHttp } from '@brix-sdk/runtime-sdk-react';

// In a component: useHttp, not fetch or axios
const http = useHttp();
const users = await http.get<User[]>('/api/users');
```

**Implementation:** `@brix-sdk/infra-adapter-http-web`.

---

### AuthCapability

The caller of the current request, as the host verified it: ask it who calls, not what the caller may do. The permissions
and the role that an `AuthenticatedPrincipal` holds are those of the token, and the token of a tenant's user names no
permission. The runtime checks the permissions an endpoint names under `authorization.permissions` before your handler
runs (see [Endpoints](../guides/endpoints.md)) and hands the handler the result with the invocation. Authorization checks
a permission code, never a role name (super-admin BRX-SA-AUTH-006, multi-tenant T-29).

```java
public interface AuthCapability {

    /** The caller, or null when the request is not authenticated. */
    Principal getCurrentPrincipal();

    default boolean isAuthenticated() { ... }

    /** The caller's tenant, or null outside a tenant. */
    default String getTenantId() { ... }
}
```

**Usage:**

What the caller may do, ask the invocation. An endpoint that lets a caller in with any of two permissions finds out which
one the caller holds:

```java
// Shows the order's history only to a caller who may read orders, one of the permissions this endpoint declares.
boolean withHistory = invocation.access().permissions().contains("sample-orders:order:read");
```

---

### PersistenceCapability

A plugin's own data. The plugin maps its entities and declares Spring Data repository interfaces queried in JPQL; the
capability gives it each repository, and the runtime opens a unit of work around every handler call. The persistence
adapter keeps every read and write inside the caller's tenant (see
[Persistence](../guides/backend-development.md#persistence)).

```java
public interface PersistenceCapability {

    /**
     * One of the plugin's own repository interfaces.
     */
    <R> R repository(Class<R> repositoryType);

    /**
     * The owner's unit of work, to join or to narrow to reads.
     */
    UnitOfWork unitOfWork();
}
```

**Usage:**

```java
OrderRepository orders = context.require(PersistenceCapability.class).repository(OrderRepository.class);

// Only the caller's tenant's orders
List<Order> pending = orders.findByStatus(OrderStatus.PENDING);
```

---

### ObservabilityCapability

Log lines, measurements and attributes of the current span. The runtime opens the spans of requests, queries, commands
and events itself (see [Traces](../guides/endpoints.md#traces)); a plugin adds what only it knows.

```java
public interface ObservabilityCapability {

    /** Logs with SLF4J placeholders; info, warn, error and debug are short forms. */
    void log(LogLevel level, String message, Object... args);

    /** Records a measurement, such as a duration or a size. */
    void recordMetric(String name, double value, Map<String, String> tags);

    /** Counts one more. */
    default void incrementCounter(String name, Map<String, String> tags) { ... }

    /** The ids of the current span; empty outside a trace. */
    SpanContext currentSpan();

    void addSpanAttribute(String key, String value);
}
```

**Usage:**

```java
ObservabilityCapability observability = context.require(ObservabilityCapability.class);

observability.incrementCounter("orders.created", Map.of("channel", "web"));
observability.addSpanAttribute("order.items", String.valueOf(items.size()));
```

A tag takes few values: never a tenant, a user, an event or a URL (root BRX-RS-OTEL-006).

**Implementation:** `infra-adapter-otel`, on a host that sets `brix.infra.otel.enabled=true`. It is off by default, and
a plugin that requires this capability does not start on a host without it.

---

## How a Plugin Gets a Capability

The plugin's manifest names every capability it uses, each with the versions it accepts:

```yaml title="sample-shipping-server: META-INF/brix/plugin-manifest.yaml"
capabilities:
  required:
    - id: io.runtime.sdk.capability.PersistenceCapability
      version: ">=3.2.0 <4.0.0"
    - id: io.runtime.sdk.capability.IdGeneratorCapability
      version: ">=3.2.0 <4.0.0"
    - id: io.runtime.sdk.capability.CommandCapability
      version: ">=3.2.0 <4.0.0"
  optional: []
```

Its handler factories take them from the `PluginContext` the runtime gives them:

```java
bootstrap.bindEndpointHandlerFactory(FIND_SHIPMENT, context -> new FindShipment(new ShipmentDesk(
    context.require(PersistenceCapability.class), context.require(IdGeneratorCapability.class),
    Clock.systemUTC())));
```

`require` gives a capability the manifest lists under `required`. `find` gives one it lists under `optional`, and is
empty on a host without it. The context refuses a capability the manifest does not name, and a plugin does not start on
a host that lacks one it requires.

`PersistenceCapability`, `EventBusCapability`, `CommandCapability`, `QueryCapability` and `ExternalHttpCapability` are
the plugin's own: the runtime makes one for each plugin, bound to its data and to what its manifest declares. Every
other capability is the host's: a Spring bean of one of its adapters, whose class carries the annotation
`io.runtime.sdk.capability.registry.Capability` and which the runtime finds at startup.

The platform governs which capabilities there are, and a plugin adds none. What a plugin needs of another plugin is a
[typed query](../guides/queries.md) or a [command](../guides/events-and-commands.md), and a third party's API, such as a
payment gateway, is an [external service](../guides/external-services.md) its manifest declares.

## Next Steps

- [Plugin Model](./plugin-model) - How plugins are structured
- [Event Model](./event-model) - Integration events and commands between plugins
- [Architecture Guard](../guides/architecture-guard) - Enforcing capability-only dependencies
