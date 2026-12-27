---
id: events-and-commands
title: Events and Commands
sidebar_label: Events and Commands
sidebar_position: 2
---

# Events and Commands

This chapter is for plugin authors. It shows how a plugin publishes integration events, handles them, and sends
commands to another plugin on the platform's standard chain. You declare what you publish, subscribe to and
provide in your plugin manifest, and you write the handlers. The runtime does the rest:
- transactions, outbox and relay;
- the broker and topics;
- retries and parking;
- inbox deduplication;
- tenant binding;
- retention.

Your plugin never sees Kafka, a topic name or a consumer group.

Two sample plugins in the repository show every step. They run end to end on PostgreSQL and Kafka in the build.
Each is three artifacts:
- `-api` holds the records other code reads, such as event payloads, and their JSON schemas;
- `-core` holds the domain service, the entities and the event classes;
- `-server` holds the plugin class, the handlers, the manifest and the migration.

| Sample | Path | What it shows |
|---|---|---|
| `sample-orders` | `packages/@brix/samples/sample-orders-api`, `-core`, `-server` | An HTTP endpoint places an order; the domain service writes it and publishes a STANDARD event through the outbox and a BEST_EFFORT event. It provides the typed command `sample-orders.cancel-order` |
| `sample-shipping` | `packages/@brix/samples/sample-shipping-api`, `-core`, `-server` | A subscriber with a persistent inbox that prepares one shipment per order, and an endpoint that shows it. Refusing a shipment sends `sample-orders.cancel-order` |
| `sample-e2e` | `packages/@brix/samples/sample-e2e` | Both plugins in a host made of configuration only |

## How a message travels

```mermaid
flowchart LR
  subgraph P[Publisher unit of work]
    H[Endpoint handler] --> T[(Business tables)]
    H --> O[(Outbox)]
  end
  O -->|relay, after commit| K[["Kafka topic of the event type"]]
  K -->|one consumer group per subscription| D[Delivery]
  subgraph S[Subscriber unit of work]
    D --> I[(Inbox)]
    D --> E[Event handler] --> U[(Business tables)]
  end
  H -. BEST_EFFORT, after commit .-> K
```

1. The publisher writes its business change and the event in one local transaction. The event lands in the
   publisher's outbox, so the two commit or roll back together.
2. After the commit, the relay sends the event to the broker. If the broker cannot be reached, or cannot take the
   event for now, the relay waits and the event stays in the outbox. Waiting does not count as a failed attempt.
3. Each subscription has its own consumer. The runtime opens the subscriber's unit of work in the event's tenant,
   records `(handlerId, eventId)` in the subscriber's inbox, and calls the handler. The receipt and the handler's
   writes commit together.
4. A redelivered event finds its receipt and never reaches the handler again.

## What the platform guarantees

| Topic | Guarantee |
|---|---|
| Delivery | CRITICAL and STANDARD events are delivered **at least once** after the publisher commits, and never if it rolls back. With a persistent inbox, each handler applies an event **once**. |
| Order | A subscriber sees the events of **one event type with the same partition key** (the event's routing key) in publish order, one at a time. Of two units of work that run at the same time, either one's events may come first, unless both read the same `@Version`ed row before they publish, and change it: then only one of them commits. While an event is retried, the later events of its type and key wait for it, and no others, unless the subscription [pauses](#when-one-event-after-another-fails) or Kafka takes nothing of the type: a host handles events of different keys at the same time (see [What runs at the same time](#what-runs-at-the-same-time)). **A parked event is the exception:** parked in the publisher's outbox or at a subscription, it holds nothing back. The later events of its type and key go on, and a replayed one arrives after them, possibly at the same time as the next one. There is no order across event types or keys. `BEST_EFFORT` events keep their order only among those one host publishes. To order events of different types for one aggregate, or to ignore a replayed event that is older than what you have, put the aggregate's version in the payloads and compare it in the subscriber. |
| New subscriptions | A subscription starts at the moment it is first registered. It does not receive older events; a renamed `handlerId` is a new subscription. One that Kafka does not take at first can miss what was sent before Kafka took it, unless you set where it starts (see [Operating](#operating), a subscription Kafka does not take). For history, an operator republishes events that are still in the outbox (see [Operating](#operating)). |
| Returning subscriptions | A subscription that no host ran for a while goes on where it stopped, with what its topic still holds (7 days by default). Kafka may have forgotten its position by then: it starts with the oldest event of the topic, which can be older than the subscription, and its inbox skips what it has applied and what an operator discarded. What is parked stays parked until an operator acts. |
| Failures | A handler that throws is retried with exponential backoff and jitter. After the last attempt the event is **parked** for an operator, and the later events of its type and key go on. A handler that does not finish by its deadline counts as a failed attempt, even one that did its work and returned late: its writes and the inbox receipt roll back. So does a handler that cannot reach a service it calls. One that does not come back at all is parked at once, and the other events go on (see [A handler that does not come back](#a-handler-that-does-not-come-back)). When ten different events in a row are not done, the subscription pauses until one is, for 24 hours at most (see [When one event after another fails](#when-one-event-after-another-fails)). A command's handler can instead reject the command, which ends it without a retry (see [Providing a command](#providing-a-command)). |
| Outages | If the subscriber's database is down or does not answer, or its plugin has not started yet, the events wait. If the brokers refuse writes (too few replicas, no leader, an ACL), the events of that type wait in the outbox and the other types go on. Attempts are not used up, and the event is delivered once the cause is gone. A wait has a limit, 24 hours by default: an event that has waited that long is parked, and the later events of its type and key go on. While Kafka cannot be reached at all, the relay pauses: nothing is tried, so nothing is parked. |
| Tenancy | A TENANT event is handled in its own tenant; a PLATFORM event in none. The runtime binds the producer, and refuses an event of a tenant the publishing unit of work does not reach: an event cannot claim another publisher or tenant. |
| Contracts | Each event type has one publisher. Its payload has a versioned JSON schema, and subscribers name the schema range they accept. |

## Publishing an event

### 1. Declare it

```yaml title="sample-orders-server: META-INF/brix/plugin-manifest.yaml (excerpt)"
capabilities:
  required:
    - id: io.runtime.sdk.capability.EventBusCapability
      version: ">=3.0.10 <4.0.0"
    - id: io.runtime.sdk.capability.PersistenceCapability
      version: ">=3.2.0 <4.0.0"
    - id: io.runtime.sdk.capability.IdGeneratorCapability
      version: ">=3.2.0 <4.0.0"
  optional: []
events:
  publishes:
    # Through the outbox, in the order's unit of work: delivered at least once after the order commits.
    - eventType: SampleOrderPlaced
      schemaRef: brix://schemas/sample-orders/sample-order-placed/1.0.0
      version: 1.0.0
      reliability: STANDARD
    # Sent after the commit, not retried: for nothing that must happen.
    - eventType: SampleOrderActivity
      schemaRef: brix://schemas/sample-orders/sample-order-activity/1.0.0
      version: 1.0.0
      reliability: BEST_EFFORT
  subscribes: []
# The platform creates sample_orders_outbox from its own versioned migrations; db/migration/sample-orders holds only
# the plugin's business tables.
data:
  storageId: sample_orders
  schema: sample-orders
  migrationLocation: db/migration/sample-orders
  outbox: sample_orders_outbox
```

- The event type needs no plugin prefix, but only one plugin in a host may declare it under `events.publishes`. If
  two do, neither starts.
- `data.outbox` is always `<storageId>_outbox`.

Choose the reliability per event type:

| Reliability | Path | Use it for |
|---|---|---|
| `CRITICAL` | Outbox, in your unit of work | Facts other plugins must act on and that you would page someone about if they stalled |
| `STANDARD` | Outbox, in your unit of work | Most business facts |
| `BEST_EFFORT` | Put in the host's queue after your unit of work commits, and sent from there; no outbox, no retry | Signals nothing depends on, such as activity feeds and refresh hints |

CRITICAL and STANDARD travel the same path. The difference is how you alert on them. A plugin that publishes only
BEST_EFFORT events needs no outbox.

Publishing a BEST_EFFORT event never waits for Kafka. The host drops it when Kafka does not take it, when the host
already holds 1,000 such events (or 16 MB of them) that Kafka has not answered, and when the host stops and Kafka has not
answered within 5 seconds. Every event it drops is counted ([Operating](#operating)); what a killed host held is lost
without a count. The limit holds for one unit of work too: the events leave together when it commits, so one that
publishes thousands of them loses most of them, even while Kafka is well. Publish fewer per unit of work, or declare the
type `STANDARD`.

### 2. Write the schema

Put the schema at `META-INF/brix/schemas/<pluginId>/<name>/<version>.json`, in your api artifact. Its `$id` must
equal the `schemaRef`. It must allow no other fields, and it must name exactly the fields of the payload record:

```json title="sample-orders-api: META-INF/brix/schemas/sample-orders/sample-order-placed/1.0.0.json"
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "$id": "brix://schemas/sample-orders/sample-order-placed/1.0.0",
  "title": "An order was placed",
  "description": "Payload of SampleOrderPlaced. sample-orders publishes it STANDARD, TENANT-scoped, through its outbox in the unit of work that places the order. version is the order's version, for subscribers that order events of several types (Kafka design D31). x-brix-classification marks each field (root BRX-RS-SECURITY-008).",
  "type": "object",
  "additionalProperties": false,
  "required": ["tenantId", "orderId", "sku", "quantity", "version"],
  "properties": {
    "tenantId": { "type": "integer", "x-brix-classification": "internal-identifier" },
    "orderId": { "type": "string", "maxLength": 32, "x-brix-classification": "internal-identifier" },
    "sku": { "type": "string", "maxLength": 64, "x-brix-classification": "operational" },
    "quantity": { "type": "integer", "minimum": 1, "maximum": 1000, "x-brix-classification": "operational" },
    "version": { "type": "integer", "minimum": 1, "x-brix-classification": "operational" }
  }
}
```

`x-brix-classification` gives each field its data class. Classify the fields of your own schemas the same way.

The payload record sits next to the schema, in `sample-orders-api`:

```java title="sample-orders-api: SampleOrderPlacedPayload.java"
public record SampleOrderPlacedPayload(long tenantId, String orderId, String sku, int quantity, long version) {
}
```

Next to the schema, an event contract file names the event, its version and its payload schema, so the contract
tools check and pin the schema like those of queries and commands:

```json title="sample-orders-api: META-INF/brix/events/SampleOrderPlaced/1.0.0.json"
{
  "eventType": "SampleOrderPlaced",
  "version": "1.0.0",
  "payload": "brix://schemas/sample-orders/sample-order-placed/1.0.0",
  "description": "an order was placed; STANDARD, in the order's tenant"
}
```

The module that holds them runs `ContractSourcesTest` (see [Queries](./queries.md#1-write-the-contract)). For an
event it generates nothing: the payload record stays yours. It checks the schema against the contract subset (an
array may go without `maxItems` here) and against its earlier minor versions, and lists the event and the schema's
content hash in `contracts.api`.

Every published event declares its schema: the runtime checks each payload against it when you publish (see
[How the runtime checks a payload](#how-the-runtime-checks-a-payload)). It refuses to start a plugin whose publication
has no `schemaRef`, or whose schema file is missing, has another `$id` or does not compile. Check that the payload
matches the schema, and that the event has its contract file, in your own build with `EventSchemaContract` from the
`runtime-orchestrator` test jar:

```java title="sample-orders-server: SampleOrdersEventSchemasTest.java (excerpt)"
EventSchemaContract.verify(SampleOrdersPlugin.class, Map.of(
    SampleOrderEvents.PLACED, new SampleOrderPlacedPayload(42L, "1001", "sku-1", 2, 1L),
    SampleOrderEvents.ACTIVITY, new SampleOrderActivityPayload(42L, "1001", "placed")));
```

To change a contract compatibly, add an optional field or an enum value in a new minor version, with its own
schema and contract files; a published file never changes (see
[Changing a contract](./queries.md#1-write-the-contract)). A breaking change is a new major version, and subscribers
opt in by widening their `schemaRange`. Bring the wider range to every host before any host publishes the new version:
an event outside the range is parked. A subscriber whose record does not know an enum value reads it as null.

#### The payload on the wire

The runtime writes and reads every event and command payload itself, by fixed rules. The host's Jackson
configuration does not change them: no `spring.jackson.*` property, customizer, module or other `ObjectMapper` of
the host or of a plugin reaches the payloads.

| Java type | JSON |
|---|---|
| record component | a member of the same name |
| `null`, or an empty `Optional` | the member is left out, of a record and of a `Map` |
| `String` | a string, UTF-8, with no escape for characters outside ASCII |
| `int`, `long`, `Integer`, `Long` | an integer, every digit (ids above 2^53 included) |
| `BigDecimal` | a number with its scale and every digit, in plain notation: `10.50`, `1000` (never `1E+3`) |
| `boolean` | `true` or `false`, written even when `false` |
| `Instant` | RFC 3339 in UTC with every digit of its fraction: `"2026-12-08T11:30:16.123456Z"` |
| `LocalDate` | `"2026-12-31"` |
| enum | the constant's name, never its `toString()` or its index |
| `List` | an array, even with one element |

A type outside this table is written as these settings write it, such as a `LocalDateTime` as
`"2026-12-10T12:00:00"`, a `double` as `0.1` (NaN and the infinities as the strings `"NaN"`, `"Infinity"`) and a
`Duration` as `"PT1M30S"`. Whether that is valid is your schema's to say: the runtime checks the JSON, not the Java
type. A `double` that Java writes with an exponent, such as `1.0E300`, is carried in plain notation with all its
digits, and counts so against the [size limit](#how-large-a-payload-may-be).

```json title="what a payload of every type looks like on the wire (its note is null, so it is left out)"
{"tenantId":1034986858917924864,"orderId":"订单-1001 café","attempts":3,"amount":10.50,"paidAt":"2026-12-08T11:30:16.123456Z","dueDate":"2026-12-31","status":"PARTLY_PAID","refunded":false,"items":[7],"line":{"sku":"sku-1","count":2}}
```

- Only the JSON value counts. Don't depend on the order of members, on white space or on escapes: the outbox stores
  the payload as PostgreSQL JSONB, which reorders and spaces it.
- An optional property is left out, not sent as `null`. Give it its plain type in the schema, as the contract subset
  does.
- The runtime reads the payload into the handler's type. It ignores a member the type does not know, and reads an enum
  value the type does not know, and a member that is missing, as null. A number is read exactly, so one with a decimal
  point, such as `10.50`, does not decode to an integer type. A date-time does not decode to a `LocalDate`, nor a number
  to an enum or a `boolean`. A payload that does not decode to the type is parked as `EVENT_PAYLOAD_INVALID`, or the
  command as `COMMAND_PAYLOAD_INVALID`.
- Give each member the type that the table names for the contract's: some others take the value and change what it means.
  An integer decodes to an `Instant`, as seconds since 1970.
- So give a member the contract does not require a type that can be null, `Integer`, not `int`, and `Boolean`, not
  `boolean`, and say in your handler what its absence means. A primitive has no value for "not there": the runtime does
  not make it 0 or `false`, and parks the message.
- Write the payload type as a record. Another class with a primitive that its constructor does not take, in a field or a
  setter, cannot tell whether that member came: a plugin whose handler names such a type does not start.
- Both transports hand the payload over as it was committed. The Kafka transport carries it in its envelope as
  these rules write it, also when an operator replays a parked event, so `10.50` arrives as `10.50` with every digit,
  and a command's provider takes its key with the same fingerprint as in process. A record that was on a topic before
  the platform did so carries the value it was sent with.
- `EventSchemaContract` validates your sample payload written by these rules, as the outbox writes it, under the
  rules below, so it fails your build where a host would refuse the event. It takes a `Duration` or a `Period` as the
  string it is written as.

#### How large a payload may be

A payload takes at most 262,144 bytes (256 KiB) of UTF-8, as the runtime writes it by the rules above and as the
transports carry it. The limit is the same for events and commands, for every reliability, and on every host and
transport; no setting changes it. The runtime measures a payload first, before it checks it against its schema, and
refuses one over the limit in the publish or submit call with `event.payload_too_large` or
`command.payload_too_large` (see the tables below). As with a schema violation, nothing is written or sent, and the
exception rolls your unit of work back. The exception and the WARN line give the payload's `size` and the `limit` in
bytes, never a value.

- It counts bytes, not characters: a character outside ASCII takes two to four (`é` two, `汉` three, an emoji four).
- It counts a payload as the transports carry it, with every number in plain notation. A `double` that Java writes
  with an exponent counts with all its digits: `1.0E300` takes 7 bytes as written and 301 as carried, so a payload of
  many such numbers can be over the limit although its written form is small.
- A payload the runtime writes but cannot read back can be neither measured nor carried, such as a number of more
  than 1,000 digits (a `BigDecimal` of `1E+1000` is written with all 1,001). An event is refused with
  `event.payload_invalid` (`payload_unreadable`), a command with `command.invalid`.
- Keep a large content, such as a file, an image or the text of a report, out of the payload: store it with
  `FileStorageCapability` and carry its path (a claim check). Each subscriber reads the content when it needs it,
  and each delivery, retry and replay carries a few bytes instead of the content. The path names the same file for
  every plugin of the event's tenant. An event for the platform has no tenant, so its subscribers do not find a file
  that a call of a tenant stored.

#### How the runtime checks a payload

When you publish an event, the runtime writes its payload by the rules above and validates the JSON against the
schema your manifest declares for the event type: a CRITICAL or STANDARD event before it is written to the outbox, a
BEST_EFFORT event before it is handed to its sender. The schemas compile when your plugin starts. The rules are the
same on every host, and neither a host nor a plugin can turn them off:

- JSON Schema 2020-12. A schema that names another dialect does not compile.
- `format` is checked: a `date-time` is an RFC 3339 date-time with its offset (`2026-12-10T12:00:00+09:00` or
  `...Z`; an `Instant` is always written so), and a `date` is an RFC 3339 full-date that exists (`2026-02-30` is
  refused). An `integer` whose `format` is `int32` lies within 32 signed bits; one whose `format` is `int64`, or that
  has no `format`, within 64, as the generated contract types read it.
- A keyword that starts with `x-brix-`, such as `x-brix-classification`, is an annotation: it changes no result.
- Every other keyword means what JSON Schema says: `pattern` is not anchored (write `^...$` to match the whole
  string), and `maxLength` counts characters as code points. In a `pattern`, `\s` is ECMA-262's white space, as JSON
  Schema says: tab, vertical tab, form feed, U+FEFF, every Unicode space separator (such as the space, U+00A0 and
  U+3000 IDEOGRAPHIC SPACE) and the line terminators LF, CR, U+2028 and U+2029. `\S` is any other character, so
  `"pattern": "\\S"` refuses a value of full-width spaces.
- A `$ref` names another brix schema on the class path (`brix://schemas/...`, or relative to the schema's `$id`) or
  a place in its own document (`#/$defs/...`). The schemas a schema refers to compile with it when your plugin
  starts, so a reference that leads nowhere stops the plugin, not an event.

A payload that breaks its schema is refused in the publish call with `event.payload_invalid` (see the table below):
nothing is written or sent, and the exception rolls your unit of work back, so the business change and the event
commit together or not at all. If your code catches it, your change commits without the event.
The WARN line lists each violation by where it is and the rule it breaks, such as
`violations=[/targetId maxLength, /tenantId required, (root) additionalProperties]`, never a value of the payload: a
missing member is named by the schema's name for it, an extra one only by the object it is in, and a member name your
schema does not declare, such as a map's key, is written `*` (`/scores/* maximum`). Subscribers still read leniently,
as above; they do not validate again.

### 3. Write the event class

The event class lives in your core artifact, next to the domain service that publishes it. The event type names
are constants in the api artifact:

```java title="sample-orders-api: SampleOrderEvents.java (excerpt)"
/** An order was placed: STANDARD, through the outbox; payload {@link SampleOrderPlacedPayload}. */
public static final String PLACED = "SampleOrderPlaced";
```

```java title="sample-orders-core: SampleOrderPlaced.java"
public final class SampleOrderPlaced extends IntegrationEvent {

    private final SampleOrderPlacedPayload payload;

    SampleOrderPlaced(SampleOrder order) {
        super(order.tenantId());
        this.payload = new SampleOrderPlacedPayload(order.tenantId(), String.valueOf(order.getId()), order.sku(),
            order.quantity(), order.version());
    }

    @Override
    public String eventTypeId() {
        return SampleOrderEvents.PLACED;
    }

    @Override
    public String getRoutingKey() {
        return "order." + payload.orderId();
    }

    @Override
    public Object payload() {
        return payload;
    }
}
```

- `super(tenantId)` makes it a TENANT event, of that tenant and no other. An event that belongs to no tenant says so,
  `super(EventScope.PLATFORM)`; leaving both out does not compile, and the runtime fills no tenant in. The event does
  not say who publishes it: the runtime knows.
- `eventTypeId()` returns the `eventType` the manifest declares under `events.publishes`.
- `getRoutingKey()` is the partition key: a subscriber sees the `SampleOrderPlaced` events of one order in publish
  order, and while one of them fails, the later ones of that order wait.
  - Name the smallest thing whose events must stay in order: the order, not the shop, whose other orders would all wait.
  - Make it unique over the whole platform, as an id from `IdGeneratorCapability` is. Put the tenant's id before a number
    that every tenant counts for itself, or the orders 1001 of two tenants wait for each other.
  - It must not be null or blank: the runtime refuses such an event, it does not take the event id instead.
- `payload()` is what subscribers receive: the api record that the schema describes.
- The rest of the envelope is the runtime's: the event's id and time, the schema version your manifest declares, and the
  trace of the call you publish in.
- The constructor is package-private, so only the core creates the event.

### 4. Publish inside your unit of work

Get the bus and the persistence capability in a handler factory, and hand them to the domain service:

```java title="sample-orders-server: SampleOrdersPlugin.java (excerpt)"
bootstrap.bindEndpointHandlerFactory(PLACE_ORDER, context -> new PlaceOrder(new OrderPlacement(
    context.require(PersistenceCapability.class),
    context.require(EventBusCapability.class),
    context.require(IdGeneratorCapability.class),
    Clock.systemUTC())));
```

The domain service publishes where the business change happens, in the same unit of work:

```java title="sample-orders-core: OrderPlacement.java (excerpt)"
return persistence.unitOfWork().required(() -> {
    SampleOrder placed = SampleOrder.place(Long.parseLong(ids.generate()), tenantId, request.sku(),
        request.quantity(), OffsetDateTime.now(clock));
    persistence.repository(SampleOrderRepository.class).save(placed);
    events.publishIntegration(new SampleOrderPlaced(placed));
    events.publishIntegration(new SampleOrderActivity(placed, "placed"));
    return placed;
});
```

`SampleOrderPlaced` is STANDARD: it goes into the outbox in this transaction, and exists if and only if the order
does. `SampleOrderActivity` is BEST_EFFORT: it goes into the host's queue once the transaction has committed, and the
call does not wait until it is sent.

The runtime refuses a publish in the call, before it writes or sends anything, with an `EventPublishException` and a
stable code. Each code declares its category, which gives the status an endpoint answers when you let the failure out.
The first six are your plugin's defect, which the caller cannot fix: they answer 500 with the code, and a command or
event handler that runs into one is retried and then parked. The last says that the call ran out of time:

| Code | When (the `reason` the runtime logs) | Status |
|---|---|---|
| `event.undeclared` | The event type is not under your `events.publishes` (`not_declared`), its `reliability` is not one the runtime knows (`reliability_invalid`), or a CRITICAL or STANDARD event has no `data.outbox` to go to (`no_outbox`) | 500 |
| `event.no_active_transaction` | A CRITICAL or STANDARD event outside your unit of work (`no_unit_of_work`) or in a read-only one (`read_only`; a GET endpoint runs read-only), or a TENANT BEST_EFFORT event outside your unit of work (`no_unit_of_work`) | 500 |
| `event.tenant_unreached` | A TENANT event names a tenant your unit of work does not reach (`tenant_unreached`) | 500 |
| `event.invalid` | An event whose `getRoutingKey()` is null or blank (`partition_key_missing`) | 500 |
| `event.payload_invalid` | The event's `payload()` is null (`payload_missing`), it does not write, such as a getter that throws (`payload_unwritable`), it does not read back, such as a number of more than 1,000 digits (`payload_unreadable`), or it breaks its schema (`schema_violation`, see [How the runtime checks a payload](#how-the-runtime-checks-a-payload)) | 500 |
| `event.payload_too_large` | The payload takes more than 262,144 UTF-8 bytes, as written or as carried (`payload_too_large`, see [How large a payload may be](#how-large-a-payload-may-be)) | 500 |
| `event.deadline_exceeded` | A BEST_EFFORT event outside a unit of work after the deadline of the call that publishes it, or an event whose payload is still checked against its schema then (`deadline_passed`) | 504, as `endpoint.deadline_exceeded` |

The exception carries the code, the event type as `eventType` and the cause, and for `event.payload_too_large` the
payload's `size` and the `limit`, nothing else. The endpoint does not log a failure with a known code, so the runtime
says why in one WARN line, `event=event.publish_refused`, with the code, your plugin (`owner`), the event type, the
event id and the `reason`, for `schema_violation` the `violations` and for `payload_too_large` the `size` and the
`limit`, never a value of the event. Your plugin's bus is the only event bus: the host's direct bus, which only
modules that were not yet plugins used, is gone since 3.3.0 (standard-link plan D249).

### 5. Publish from an internal contract

An internal contract that changes your data says so in the same way. Its factory asks for the bus with
`requireOwnerCapability` and gets the one your handlers get:

```java title="Your InternalContractProvider (excerpt)"
bootstrap.bind(OrderAdministration.CONTRACT_ID, OrderAdministration.class, context -> new OrderCorrections(
    context.requireOwnerCapability(PersistenceCapability.class),
    context.requireOwnerCapability(EventBusCapability.class)));
```

The runtime runs each call of the contract in your unit of work, in the tenant the call names, so everything above
holds: a CRITICAL or STANDARD event goes into your outbox and commits or rolls back with the call's writes, the relay
delivers it after the commit, and a TENANT event names the tenant the call names. The contract opens no unit of work
of its own.

- Your manifest declares `EventBusCapability` under `capabilities`, as for your handlers. Without it the factory's
  request fails with `internal_contract.owner_capability_undeclared`, and the host does not start.
- A host without owner persistence gives your plugin no bus of its own, and the request fails with
  `internal_contract.owner_event_bus_missing`. The host has no event bus of its own to hand a contract instead: none
  could take part in your transaction.
- A platform operational module's contracts get no bus: the module owns no data.

The samples do this. When an operator changes an order's quantity through sample-orders' internal contract,
`OrderCorrections` publishes `SampleOrderQuantityAdjusted`, and sample-shipping's shipment follows it. The event
carries the order as it is after the change, with its version, not the difference. It can reach a subscriber before
the order's `SampleOrderPlaced`, because events of different types are not ordered (see
[What the platform guarantees](#what-the-platform-guarantees)). So sample-shipping lets either event prepare the
shipment and keeps whichever state is newer.

## Handling an event

### 1. Declare the subscription

```yaml title="sample-shipping-server: META-INF/brix/plugin-manifest.yaml (excerpt)"
capabilities:
  required:
    - id: io.runtime.sdk.capability.PersistenceCapability
      version: ">=3.2.0 <4.0.0"
    - id: io.runtime.sdk.capability.IdGeneratorCapability
      version: ">=3.2.0 <4.0.0"
  optional: []
events:
  publishes: []
  subscribes:
    - subscriptionId: prepare-shipment
      eventType: SampleOrderPlaced
      # Any 1.x of the publisher's schema; a 2.0.0 event is parked instead of misread.
      schemaRange: ">=1.0.0 <2.0.0"
      handlerId: sample-shipping.prepare-shipment.v1
      # A TENANT event is handled in its own tenant.
      scopePolicyRef: event-envelope
      # Only the plugin that declares SampleOrderPlaced may publish it.
      publisherPolicyRef: sample-orders-owner
      timeoutPolicyRef: event-standard
      concurrencyPolicyRef: partition-serial
      retryPolicyRef: event-standard
      idempotencyPolicyRef: persistent-inbox
# The platform creates sample_shipping_inbox from its own versioned migrations; db/migration/sample-shipping holds
# only the plugin's business tables.
data:
  storageId: sample_shipping
  schema: sample-shipping
  migrationLocation: db/migration/sample-shipping
  inbox: sample_shipping_inbox
```

- `publisherPolicyRef` is `<publisher pluginId>-owner`. If another plugin publishes the event type, the subscriber
  does not start.
- `data.inbox` is always `<storageId>_inbox`.
- `handlerId` identifies the subscription for good: its consumer group, its inbox rows and its parked events. Keep
  it stable. Change it, for example by adding `.v2`, only when you want a new subscription that starts from now. One
  that takes another event type is a new subscription: under its old `handlerId` it would start with the oldest event
  of the new type's topic.
- The platform's policy catalog has `event-envelope` for the scope, which is the event's own tenant, or none for a
  platform event; `event-standard` for retry and timeout; and `partition-serial` for concurrency. The runtime refuses an
  unknown policy at startup.
- Use `persistent-inbox` unless the event is BEST_EFFORT and your handler is harmless to repeat. In that case,
  `no-durable-idempotency` needs no inbox.

### 2. Write the handler

The handler class names its payload type, and the runtime decodes each event into it. Keep your own record of the
fields you read rather than depending on the publisher's classes: the two plugins share only the schema.
`sample-shipping` keeps that record in its core and depends on no `sample-orders` artifact:

```java title="sample-shipping-core: OrderPlaced.java"
public record OrderPlaced(long tenantId, String orderId, String sku, int quantity, long version) {
}
```

The handler, in the server artifact, hands the event to the core's domain service:

```java title="sample-shipping-server: PrepareShipment.java"
final class PrepareShipment implements EventHandler<OrderPlaced> {

    private final ShipmentDesk shipments;

    PrepareShipment(ShipmentDesk shipments) {
        this.shipments = Objects.requireNonNull(shipments, "shipments must not be null");
    }

    @Override
    public CompletionStage<Void> handle(EventInvocation<OrderPlaced> invocation) {
        shipments.prepare(invocation.event().payload());
        return CompletableFuture.completedFuture(null);
    }
}
```

```java title="sample-shipping-core: ShipmentDesk.java (excerpt)"
public SampleShipment prepare(OrderPlaced order) {
    Objects.requireNonNull(order, "order must not be null");
    return persistence.unitOfWork().required(() -> persistence.repository(SampleShipmentRepository.class)
        .save(SampleShipment.prepare(Long.parseLong(ids.generate()), order, OffsetDateTime.now(clock))));
}
```

The plugin class binds the handler's factory under the subscription's `handlerId`:

```java title="sample-shipping-server: SampleShippingPlugin.java (excerpt)"
bootstrap.bindEventHandlerFactory(PREPARE_SHIPMENT, context -> new PrepareShipment(desk(context)));
// ...
private static ShipmentDesk desk(PluginContext context) {
    return new ShipmentDesk(context.require(PersistenceCapability.class),
        context.require(IdGeneratorCapability.class), Clock.systemUTC());
}
```

- The runtime calls the handler inside your unit of work, already in the event's tenant. `required(...)` in
  `ShipmentDesk` joins it, so the shipment and the inbox receipt commit together. Do the work synchronously and
  return a completed stage.
- The runtime makes one handler for the subscription and calls it for events of different keys
  [at the same time](#what-runs-at-the-same-time). Keep nothing in its fields. Where two events of different keys, or an
  event and a request, can change one row, give the entity a `@Version` or lock the row
  (see [Changing one row from two handlers](#changing-one-row-from-two-handlers)).
- To fail, throw. Your writes and the inbox receipt roll back, and the event is retried.
- Finish within the deadline: half the host's relay lease (`brix.outbox.relay.lease-duration`, 30 s by default),
  so 15 s. Your unit of work ends with it. At the deadline `invocation.cancellation().isCancelled()` turns true and your
  thread is interrupted; let the interrupt end your handler, and never catch it to go on. Two seconds later a statement
  that still runs is stopped and the runtime takes your database connections back. A handler that returns later rolls back
  like one that throws.
- `invocation.event()` also carries the event id, type, schema version, tenant, partition key and trace.
- The handler runs in the event's trace. While it runs, its unit of work, the commit and an email sent at the commit
  included, the logging context holds `traceparent` and `traceId`, so what is logged carries the event's trace id; the
  events, commands and external calls it makes continue that trace. An event without a well-formed W3C `traceparent`
  starts a new trace.
- `invocation.deliveryAttempt()` tells you how many attempts there have been.

### Changing one row from two handlers

Order holds for one event type and one key. A command and an event about the same order, two event types, an event and an
endpoint, or an event and the replay of an earlier one reach your data at the same time. In the sample, a member cancels
an order while an operator changes its quantity: both read version 1. Without a version the later write would store the
whole row as it read it, and the cancellation would be gone. `SampleOrder` therefore carries a `@Version`:

```java title="sample-orders-core: SampleOrder.java (excerpt)"
@Version
@Column(name = "version", nullable = false)
private long version;
```

The later of the two fails with `persistence.optimistic_lock_conflict`. A command or an event is then tried again and
sees what the other one left; an endpoint answers 409. Hibernate counts the version up when it writes, so flush before you
put it into an event:

```java title="sample-orders-core: OrderCorrections.java (excerpt)"
SampleOrder saved = orders.saveAndFlush(order);
events.publishIntegration(new SampleOrderQuantityAdjusted(saved));
```

### What runs at the same time

A host handles several events and commands at once, each on a thread of its own with a database connection. How many
depends on its connection pool. Events and commands together get half of the connections that are free for new work, and
those of one plugin a quarter, so that endpoints find connections too. A pool of 20 keeps 3 for work that starts inside
other work: 8 at once for the host, 4 for a plugin. Hikari's default pool of 10 allows 3 and 1. It is always at least one.

- An event whose turn has not come waits before its 15 seconds begin, and spends no attempt.
- When the plugin's endpoints, events and tasks together have half of the connections already, the handler waits for one
  within its 15 seconds. If none comes, the event is tried again and has spent no attempt
  ([Connections](queries.md#host-settings)).
- A place that gets free goes to the plugin that has the fewest, and in the plugin to the subscription that has the
  fewest. Events that have failed before get at most half of the places. So one with a long queue, with slow events or with
  events that keep failing leaves the others theirs. With a pool so small that a plugin has a single place, its
  subscriptions take turns, and each waits while a slow event of another one is handled.
- A subscription reads on while its handler works, up to 10,000 events past the first unfinished one of a partition (100
  without an inbox) and up to 12 MB in all, shared by the partitions the host has: with twelve of them, 1 MB
  each. An event that keeps failing holds what comes behind it on its key, and once that fills the partition's share, the
  partition's other keys wait too. A few large events are enough, so keep
  [payloads small](#how-large-a-payload-may-be).
- Kafka keeps one position per partition, that of its first unfinished event. After a crash, or when a partition goes to
  another host, the events after it are read again: the inbox skips those that were handled, and what is parked is not
  tried again. Without an inbox they are handled again.

### A handler that does not come back

Java has no way to end a thread. A handler that ignores its interrupt, as one does that waits in a `join()`, for a lock
or in a loop of its own, keeps its thread for as long as it likes. The runtime goes on without it. Five seconds after the
deadline it gives the thread up:

- The event is parked at once, with `EVENT_HANDLER_STUCK` (`COMMAND_HANDLER_STUCK` for a command). It is not tried again
  by itself: the next try would most likely cost another thread. Replay it once the plugin is repaired.
- Another thread goes on with the next event. What the lost one still does counts for nothing: its connection is gone, and
  what it calls refuses to write.
- When that has happened four times, this host leaves the subscription's consumer group, so that a broken handler does not
  take one thread after another. Threads that were at work together count as one time: what they all waited for may have
  been away for a moment only. Other hosts go on with the subscription. Where there is none, its events wait in Kafka. The
  host joins again once fewer than four times are left: each counts until its threads are back, and for an hour at least.

Bound every wait of your handler, then none of this happens to you.

### When one event after another fails

A handler that is broken fails for every event, and each of them would soon have spent its attempts and be parked. So
when ten different events of a subscription in a row are not done, the subscription pauses on that host:

- Not done is an event that is to be tried again, whatever the reason: the handler threw or took too long, or the
  database is away. One that fails again and again counts once. An event that is parked at once begins no pause. One that
  is done begins the row anew, and so does a command that its handler [rejects](#providing-a-command).
- About five seconds later one event is tried. When it is not done either, the next one is tried after twice the time,
  and so on, up to about a minute. Nothing else of the subscription starts meanwhile. The plugin's other subscriptions
  go on.
- As soon as one is done, the subscription goes on as before. Nobody has to do anything.

A try in a pause spends an attempt like any other, so each host parks some events: about ten in all when a handler is
broken for eight hours, and up to ten an hour when the events have only a few keys. Replay them once it is repaired. A
pause lasts 24 hours at most, as long as [an event may wait](#operating) (`brix.outbox.relay.max-wait`). From then on
events are tried and parked as without a pause, until one is done.

From outside, a run of events that nobody can ever handle looks like a broken handler. The good ones behind them, those of
other tenants too, wait until those have been tried, one a minute: about three hours for a hundred. When half of the
events or more are like that, the subscription pauses again and again and falls further behind every day. Once it is
behind by more than the retention of its topic, 7 days by default, Kafka deletes events that it has not read.

If a subscription's events are like that, name it in the host's settings, and it never pauses. Its name is the one that
the metrics have under `subscription`: `<pluginId>.<handlerId>`, or `<pluginId>.command.<handlerId>` for a command. The
setting takes effect when the host starts again, and the log then names the subscription under `without_pause`
(`event=event.subscriptions_started`):

```yaml title="application.yml"
brix:
  outbox:
    relay:
      subscriptions-without-pause:
        - sample-shipping.sample-shipping.prepare-shipment.v1
```

## Commands

Use a command when you need another plugin to change **its** data. Do not use an event that you expect someone to
act on. A command has exactly one provider, its owner. It travels the same outbox, broker and inbox chain as an
event, and the owner applies it once:
- the owner's inbox drops a redelivered command id;
- the owner's idempotency table drops a command whose business key an earlier command from the same sender in the
  same tenant took. With the same content it is a duplicate of that command; with other content it is a conflict.
  Neither runs. A command the owner rejects takes no key.

The sender [reads each command's status](#reading-a-commands-status) by its id.

The samples show both sides. When a member refuses a shipment, `sample-shipping` sends `sample-orders.cancel-order`,
and `sample-orders` cancels the order.

### Providing a command

**1. Write the contract** in your `-api` artifact. The command file is
`META-INF/brix/commands/<commandType>/<version>.json`:

```json title="sample-orders-api/src/main/resources/META-INF/brix/commands/sample-orders.cancel-order/1.0.0.json"
{
  "commandType": "sample-orders.cancel-order",
  "version": "1.0.0",
  "request": "brix://schemas/sample-orders/cancel-order/1.0.0",
  "description": "asks sample-orders to cancel an order of the command's tenant; an order already cancelled stays as it is"
}
```

A command's name is `<your plugin id>.<name>` in lower case, like a query's: no two plugins can provide one name, and a
sender sees whose data it asks to change. The manifest check refuses any other.

The request schema goes under `META-INF/brix/schemas/<plugin>/<name>/<version>.json`, like every other schema:

```json title="sample-orders-api/src/main/resources/META-INF/brix/schemas/sample-orders/cancel-order/1.0.0.json"
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "$id": "brix://schemas/sample-orders/cancel-order/1.0.0",
  "title": "Cancel an order",
  "type": "object",
  "additionalProperties": false,
  "required": ["orderId", "reason"],
  "properties": {
    "orderId": { "type": "string", "minLength": 1, "maxLength": 32, "x-brix-classification": "internal-identifier" },
    "reason": {
      "type": "string",
      "enum": ["SHIPPING_REFUSED"],
      "description": "why the sender asks for the cancellation",
      "x-brix-classification": "operational"
    }
  }
}
```

The generator that writes query types writes command types too, and the same `ContractSourcesTest` keeps them in
step (see [Queries](./queries.md#1-write-the-contract)). For this contract it writes the record `CancelOrder` with
its enum `Reason`, and `SampleOrdersCommands.CANCEL_ORDER`, a `CommandType<CancelOrder>`, in a constants class
marked `@GeneratedContractConstants`; the plugin profile refuses `CommandType.of` in any class without that mark, so
senders take the constant and never make a command type themselves. The schema subset and the
rules for a new version are the same as for queries. The sample has since published 1.1.0, which adds `DAMAGED` at
the end of `reason`'s enum; the 1.0.0 files stay, and the types follow the newest minor version.

**2. Declare it**, with one policy of each kind (see [Command policies](#command-policies)) and the inbox commands
arrive through:

```yaml title="sample-orders-server/src/main/resources/META-INF/brix/plugin-manifest.yaml"
commands:
  provides:
    - commandType: sample-orders.cancel-order
      request:
        schemaRef: brix://schemas/sample-orders/cancel-order/1.1.0
      handlerId: sample-orders.cancel-order.v1
      scopePolicyRef: command-envelope
      accessPolicyRef: declared-consumers
      timeoutPolicyRef: command-standard
      concurrencyPolicyRef: partition-serial
      retryPolicyRef: command-transient-retry
      idempotencyPolicyRef: command-key
data:
  storageId: sample_orders
  inbox: sample_orders_inbox                # commands arrive through your inbox
```

A provider also requires `PersistenceCapability`.

**3. Write the handler** and bind it under the manifest's handler id:

```java
bootstrap.bindCommandHandlerFactory("sample-orders.cancel-order.v1",
    context -> new CancelOrderHandler(placement(context)));

final class CancelOrderHandler implements CommandHandler<CancelOrder> {
    @Override
    public CompletionStage<Void> handle(CommandInvocation<CancelOrder> invocation) {
        CancelOrder command = invocation.command().payload();
        parse(command.orderId())
            .flatMap(orderId -> orders.cancel(orderId, command.reason().name()))
            .orElseThrow(() -> new SampleOrdersException(SampleOrdersException.Code.ORDER_NOT_FOUND));
        return CompletableFuture.completedFuture(null);
    }
}
```

- The handler takes the generated request type, `CancelOrder`. When the plugin starts, the runtime checks that it
  carries the `@ContractSchema` of `request.schemaRef`, as it checks a query handler's types: a type of another
  schema, or of none, stops the plugin (root A-22).
- The runtime runs the handler in your unit of work, bound to the command's tenant (none for a platform command),
  after it has recorded the inbox receipt and the business key. Your writes commit with them.
- To reject a command, throw a `BrixException` whose code's category is `INVALID`, `DENIED`, `NOT_FOUND` or
  `CONFLICT`. The sample does that with `sample-orders.order_not_found` (`NOT_FOUND`) for an order it does not have.
  - Your writes roll back. The runtime then records the rejection with your code, in a short transaction of its own.
  - The sender reads `REJECTED` with the code. The command is not retried or parked.
  - It takes no business key, so a later command with the same key runs.
  - Reject only when trying again cannot help: a rejection is final for that command.
  - An error that you throw for a persistence failure of another category does not reject, whatever its code: keep that
    failure as the cause ([Backend Development](./backend-development.md#units-of-work)).
- Any other failure rolls back too, and the command is retried and then parked like an event. That covers an
  exception without a code and a code of another category (`ABORTED`, `UNAVAILABLE`, `DEADLINE_EXCEEDED`,
  `INTERNAL`). `ABORTED` means a concurrent change got in the way, such as another write to the same row first: the
  next try may succeed. A handler that does not finish by the deadline rolls back too, as for events. A stage that
  completes exceptionally counts as a throw.
- A persistence failure counts by its code's category as well: `persistence.unique_constraint_violation` (`CONFLICT`)
  and `persistence.entity_not_found` (`NOT_FOUND`) reject the command, the others are retried. Your writes reach the
  database when your unit of work flushes, at its commit unless you flush first. A duplicate found at the commit,
  after your handler returned, is not your handler's rejection: the command is retried and in the end parked. To
  reject a duplicate or a missing entity, flush in the handler (`saveAndFlush`) or check first, and let the failure
  out of the handler, or throw a code of your own with the failure as its cause
  ([Backend Development](./backend-development.md#persistence)).
- So does a failure of a command your handler sends, a query it calls or an email it sends: `command.access_denied`
  and `query.access_denied` (`DENIED`: the user the command acts for lacks the permission) reject the command, the
  others are retried ([Failures](./endpoints.md#failures) lists them with their statuses).
- `invocation.command()` carries the command id, type, schema version, sender (`producerPluginId`), tenant, business
  key and trace, and the user the sender acted for when the access policy needs one.
- The handler runs in the command's trace, with `traceparent` and `traceId` in the logging context until its unit of
  work has committed, as an event handler does.
- A command has no reply. If someone needs the outcome, publish it as your own event.

### Sending a command

**1. Depend on the owner's api artifact**, and on nothing else of it (root LIFE-010):

```xml title="sample-shipping-server/pom.xml"
<dependency>
    <groupId>io.brix.samples</groupId>
    <artifactId>sample-orders-api</artifactId>
    <version>${project.version}</version>
</dependency>
```

**2. Declare it**, with `CommandCapability` and the outbox your commands leave through:

```yaml title="sample-shipping-server/src/main/resources/META-INF/brix/plugin-manifest.yaml"
capabilities:
  required:
    - id: io.runtime.sdk.capability.CommandCapability
      version: ">=3.2.0 <4.0.0"
commands:
  consumes:
    - commandType: sample-orders.cancel-order
      versionRange: ">=1.0.0 <2.0.0"
      required: true
data:
  storageId: sample_shipping
  outbox: sample_shipping_outbox            # commands leave through your outbox
```

You name no policies: the command is delivered under the ones its provider declares (see
[Command policies](#command-policies)). With `required: true` your plugin starts only on a host where a plugin provides
the command in the declared range.
With `required: false` it starts anyway, and a submission fails with `command.provider_missing` while no plugin
provides the command.

**3. Send it** from a handler. Take the client once, in the handler factory:

```java
bootstrap.bindEndpointHandlerFactory("sample-shipping.refuse-shipment.v1", context -> new RefuseShipment(desk(context),
    context.require(CommandCapability.class).client(SampleOrdersCommands.CANCEL_ORDER)));
```

`client(...)` checks the type there, so a wrong one stops your plugin's start instead of failing a later submission:
the command must be under your `commands.consumes` in the declared range, and its request type must carry the
contract's `@ContractSchema`, exactly the request schema the owner declares when the owner runs on your host, otherwise
one of the type's version. The generated types from the owner's `-api` artifact always do.

```java title="RefuseShipment.handle"
String orderId = request.body().orderId();
if (shipments.find(tenantId, orderId).isEmpty()) {
    throw new SampleShippingException(SampleShippingException.Code.SHIPMENT_NOT_FOUND);
}
CancelOrder.Reason reason = "DAMAGED".equals(request.body().reason()) ? CancelOrder.Reason.DAMAGED
    : CancelOrder.Reason.SHIPPING_REFUSED;
CommandSubmission cancellation = cancellations.submit(
    CancelOrder.builder().orderId(orderId).reason(reason).build(), orderId);
// The manifest declares response.status 202: the cancellation is queued, not done.
return CompletableFuture.completedFuture(new RefusedShipment(orderId, cancellation.commandId()));
```

- The runtime runs every handler in your plugin's unit of work (root BRX-RS-DATA-028): a read-write one for an
  endpoint other than `GET` and `HEAD`, for an event or command handler, and for a [task](./tasks.md) unless it
  declares otherwise. The command is written to your
  outbox in that transaction and leaves after the commit. If the transaction rolls back, it never leaves. A `GET`
  endpoint's unit of work is read-only, so it cannot send a command.
- The second argument is the business key, here the order id. The owner applies one command per key from your plugin
  in a tenant, so use the id of what the command is about. Commands of one type with the same partition key run in the
  order you sent them, with the exceptions that [events have](#what-the-platform-guarantees): two units of work that run
  at the same time, and one that was parked and is replayed. The partition key is the business key, unless you name
  another as the third argument.
- Sending the key again with the same content is a harmless duplicate. Sending it with other content is a conflict:
  the owner does not run it, and you read `CONFLICT`. In the sample, refusing an order a second time with the other
  reason does that. Send new content with a key of its own.
- A command the owner rejected holds no key: a later command with the same key runs.
- Do not put personal data or secrets in a key: the owner keeps it as it is.
- The runtime fills in the rest: the tenant of the current call (outside any call, the command is a platform
  command), your plugin as the sender, and the version of the generated type. You cannot name another tenant or
  sender.
- `durableReceipt()` completes once your transaction has committed and the command is queued (status `QUEUED`). It
  does not mean the owner has applied it.
- Do not wait for the receipt in the handler that sent the command. Your transaction commits only after the handler
  has finished, so the handler would wait for itself, with its connection and every row it has locked. Answer without
  the receipt, as above.
  - `get()` and `join()` fail at once there with an `IllegalStateException`, on the receipt and on a stage made with the
    receipt's own methods, such as `thenApply`. So does a handler that returns one, because the runtime waits for the
    result before it commits. Unless you catch the exception, the transaction rolls back and nothing is sent.
  - A future that only contains the receipt is not recognized: one from `minimalCompletionStage()`, a chain that starts
    from another stage, such as `completedFuture(order).thenCompose(o -> ...durableReceipt())`, one of
    `CompletableFuture.allOf` or `anyOf`, or a future that you complete yourself. When you return it, the call fails at
    its deadline; when you `join()` it, the wait never ends.
  - Do not wait there for the command's status to change either. The command leaves after your commit, so until then
    `status(...)` answers `QUEUED`.
- A query is read-only. It cannot send a command.

### Reading a command's status

The receipt only says that the command is queued. To learn what the owner did with it, read its status with the same
client, by the id the submission returned. `sample-shipping` answers a refusal with the command id and reads it back
at `GET /api/sample-shipping/cancellations/{commandId}`:

```java
bootstrap.bindEndpointHandlerFactory("sample-shipping.find-cancellation.v1", context -> new FindCancellation(
    context.require(CommandCapability.class).client(SampleOrdersCommands.CANCEL_ORDER)));
```

```java title="FindCancellation.handle"
CommandStatus status = cancellations.status(request.body().commandId());
return CompletableFuture.completedFuture(new Cancellation(status.commandId(), status.state().name(),
    status.errorCode(), status.originalCommandId()));
```

| `state()` | Meaning |
|---|---|
| `QUEUED` | The command is durable and waits for the owner, or is on its way to it |
| `SUCCEEDED` | The owner's handler finished and its transaction committed. The command holds its business key |
| `REJECTED` | The owner's handler turned the command down, so nothing changed. `errorCode()` is the handler's code, and the business key stays free |
| `DUPLICATE` | An earlier command with the same business key took effect, so this one did not run. `originalCommandId()` names the earlier one |
| `CONFLICT` | An earlier command holds the business key with other content, so this one did not run. `errorCode()` is `command.idempotency_conflict` (`CommandStatus.IDEMPOTENCY_CONFLICT`) and `originalCommandId()` names the earlier one |
| `PARKED` | The command could not be delivered or handled and waits for an operator. `errorCode()` says why |
| `DISCARDED` | An operator discarded the parked command. It never runs |
| `UNKNOWN` | Nothing is known to you: another plugin's command, another tenant's, one past retention, or none at all |

The owner tells content apart by a fingerprint of the payload: the SHA-256 of its canonical JSON, with members sorted,
null members left out and numbers written exactly. The same content written another way, such as members in another
order, `1.0` for `1`, or a field left out instead of sent as null, is the same content. The version and the user the
command was sent for do not count.

- Only the plugin that sent a command reads its status, and only in the tenant of the call it was sent in. Anything
  else reads as `UNKNOWN`, so a plugin learns nothing about other plugins' commands.
- The owner's records are kept 30 days, like its inbox. After that the status is `UNKNOWN`.
- Reading a status has no side effects, so a `GET` endpoint or a query handler may read it. Take the client in the
  handler factory, as for sending.
- Nothing is pushed to you. Read the status when you need it, or subscribe to an event the owner publishes when the
  change you wait for has happened.

### Command policies

| Policy | Value | Effect |
|---|---|---|
| `scopePolicyRef` | `command-envelope` | The handler runs in the command's tenant, or in none for a platform command |
| `accessPolicyRef` | `declared-consumers` | Any plugin that declares the command under `commands.consumes` may send it |
| | `on-behalf-of:<permission>` | A plugin may send it only while acting for a user who holds the permission. The sender's runtime checks the user at submission and the command records the user; the owner parks a command that names none |
| `timeoutPolicyRef` | `command-standard` | The host's delivery deadline |
| `retryPolicyRef` | `command-transient-retry` | A failed delivery is tried again, up to the host's attempts and after a backoff, and then parked |
| `concurrencyPolicyRef` | `partition-serial` | One command of the type at a time per partition key, in order, and commands of different keys at the same time. A parked command holds nothing back, as for events |
| `idempotencyPolicyRef` | `command-key` | The inbox drops a repeated command id, and the idempotency table a repeated business key of the same sender and tenant: a duplicate with the same content, a conflict with other content. A rejected command takes no key |

A provider names all six. A sender names only `commandType`, `versionRange` and `required`: its commands are
delivered under the provider's policies, so the host does not start with a policy written under `commands.consumes`.
The same goes for any other field a declaration does not take, such as a `handlerId` under `commands.consumes` or a
`versionRange` under `commands.provides`. A name the runtime does not know stops the plugin at startup, and so does
an event policy name such as `event-standard` or `persistent-inbox`: the message lists what a command names
instead.

A command travels the same relay, consumer and inbox as an event, so `command-standard` and
`command-transient-retry` take the host settings that `event-standard` takes, and `partition-serial` is the same
guarantee for both. Commands have names of their own so that they can get values of their own later without a change
to your manifest.

### Command errors

`client(...)` and `submit(...)` throw `CommandSubmitException` with a stable code. Nothing is written. Each code
declares its category, which gives the status an endpoint answers when you let the failure out:

| Code | When | Status |
|---|---|---|
| `command.undeclared` | The command is not under your `commands.consumes` (from `client`) | 500 |
| `command.invalid` | From `client`: the generated type's version is outside your declared range, or its request type does not carry the contract's schema (exactly the one the owner declares when the owner runs on your host, otherwise one of the type's version). From `submit`: the payload does not encode, or does not read back, such as a number of more than 1,000 digits | 500: your plugin's defect, never the caller's |
| `command.payload_too_large` | From `submit`: the payload takes more than 262,144 UTF-8 bytes, as written or as carried (see [How large a payload may be](#how-large-a-payload-may-be)); the error gives its `size` and the `limit` | 500: your plugin's defect, never the caller's |
| `command.provider_missing` | No plugin on this host provides the command | 503 |
| `command.access_denied` | The owner takes the command only on behalf of a user with a permission, and the current caller is not one | 403 |
| `command.tenant_unreached` | You sent a tenant's command outside a unit of work of your plugin that reaches that tenant | 500 |
| `command.no_active_transaction` | The current transaction is another plugin's, or read-only | 500 |
| `command.outbox_append_failed` | Your manifest declares no `data.outbox`, or the insert failed; the error's `reason` says why the insert failed: `unavailable`, `timeout` (also when the call's deadline had passed before the insert), `integrity` or `failure` | 503 when the database was out of reach, 504 when the insert ran out of time, 500 otherwise. A command handler that runs into it is retried either way |

The owner parks a command it can never take, with a code operators see: `COMMAND_CONSUMER_UNDECLARED` (the sender
does not declare it), `COMMAND_SCHEMA_UNSUPPORTED` (another major version, a prerelease or a text that is no version),
`COMMAND_PAYLOAD_INVALID` and `COMMAND_ACCESS_DENIED`.

## Tables: what the platform creates for you

Do not write messaging DDL. When your manifest declares one of the following, the platform creates the table from
its own versioned migrations, after your migrations and in its own schema history:

| You declare | The platform creates |
|---|---|
| `data.outbox` | `<storageId>_outbox` |
| `data.inbox` | `<storageId>_inbox` |
| `commands.provides` | `<storageId>_command_idempotency` and `<storageId>_command_outcome` |
| An endpoint with `idempotency.mode: required`, or an internal contract with `replayableWrites` | `<storageId>_endpoint_idempotency` ([Repeating a call](./endpoints.md#repeating-a-call)) |
| `tasks.provides` | `<storageId>_task_run` |

The platform keeps these names for the `storageId` of every plugin on the host, whether the plugin needs the table yet
or not, and only the runtime reads and writes the tables. A plugin with an entity on one of its own or of another
plugin's does not start: give a business table another name.

A plugin that sends commands declares `data.outbox`; one that provides them declares `data.inbox`.

A row of `<storageId>_command_idempotency`, whose `status` is always `ACCEPTED`, is a command that succeeded and holds
its key. What became of a command that took no key (a duplicate, a conflict or a rejection) is in
`<storageId>_command_outcome`.

Your `data.migrationLocation` holds only your business tables. At startup the runtime checks every messaging table's
columns, keys and indexes, and refuses a plugin whose tables differ. The platform migrations are for PostgreSQL, the
reference database. There the runtime refuses a messaging table that is already there without the platform's migration
history; it takes over only five older tables of three platform modules. The refused table's migration fails and names
it, and the host does not start. Copy its rows elsewhere if you need them, drop it and start again: the platform then
creates it, and you can copy the rows back.

Business tables follow the persistence rules:
- every row names its `tenant_id`;
- ids come from `IdGeneratorCapability`, never from the database.

`SampleOrder` in `sample-orders-core` and `SampleShipment` in `sample-shipping-core` show how an entity with assigned
ids tells Spring Data that it is new.

## Identifiers you cannot change after go-live

The runtime keeps messages, receipts and positions under the names below. Once a plugin has run in production,
changing one renames nothing: it starts something new next to the old one, and what the old one held is left behind.
Choose them once. The samples show each one:

| Identifier | Sample | Kept in | What a change does | Instead |
|---|---|---|---|---|
| `pluginId` | `sample-shipping` | The publisher of its events and commands, its schema ids `brix://schemas/<pluginId>/...` and the consumer groups `brix.subscription.<pluginId>.<handlerId>` | Its subscriptions start again from now, and subscribers of its events must name the new publisher | Keep it |
| `data.storageId` | `sample_shipping` | The platform's tables `<storageId>_outbox`, `_inbox`, `_command_idempotency`, `_command_outcome`, `_endpoint_idempotency` and `_task_run`, and the histories of their migrations and yours | New, empty tables, and your own scripts run again from the first, which stops the host at the tables that are there. Messages still in the old outbox are never sent, and the new inbox does not know what was applied, so a message delivered again is applied again | Keep it (root BRX-RS-MESSAGE-023) |
| Event type | `SampleOrderPlaced` | Its topic `brix.event.<type>`, the outbox rows and every subscription to it | A new topic. Messages still in the outbox or parked keep the old name, and no subscriber reads it any more | Publish a new type next to the old one. Give each subscriber a second subscription, to the new type under a new `handlerId`; both receive the same changes for a while, so let the handlers recognise one by its business key. Remove an old subscription once it has read its topic to the end and has nothing parked, and stop the old type once the outbox holds no unsent message of it |
| Command type | `sample-orders.cancel-order` | Its topic `brix.command.<type>` and the outbox rows | A new topic. Commands still in the outbox or parked keep the old name, and the provider no longer reads it | As for an event type |
| `handlerId` of a subscription | `sample-shipping.prepare-shipment.v1` | Its consumer group, its inbox rows `(handler_id, message_id)`, its parked events and its metrics | A new subscription that starts from now: it misses what came before, and its inbox does not know what the old one applied | Change it only to start a new subscription on purpose, for example with `.v2` |
| `handlerId` of a command provider | `sample-orders.cancel-order.v1` | Its consumer group, its inbox, its idempotency rows `(handler_id, idempotency_scope, idempotency_key)` and its outcome rows `(handler_id, command_id)` | Commands still waiting in the topic are skipped, and one delivered again or sent again with a key already used runs again | Keep it |
| `handlerId` of an endpoint that replays its results | `sample-orders.place.v1` | Its rows in `<storageId>_endpoint_idempotency` | Keys taken under the old id are not found, so a repeated call runs again | Keep it |
| A published schema version | `brix://schemas/sample-orders/sample-order-placed/1.0.0` | `contracts.api`, which pins the file's SHA-256 | The module's `ContractSourcesTest` fails | Publish a new minor or major version ([Changing a contract](./queries.md#1-write-the-contract)) |
| `taskId` | `sample-orders.heartbeat` | The claims `(task_id, trigger_id)` in `<storageId>_task_run` | The claims start empty, so a trigger the old id already ran can run again | Keep it |

## Testing

| Level | How |
|---|---|
| Contract | `EventSchemaContract.verify(...)` in the publisher's build, as above |
| Domain service and handler | Plain unit tests: both are classes with constructor arguments. See [Unit tests](./backend-development.md#unit-tests). |
| End to end | Start your plugins in a host made of configuration, as `sample-e2e` does: a throwaway PostgreSQL schema, an embedded Kafka broker, real HTTP, then wait for the outbox row, the subscriber's change and the inbox receipt |
| Transport | Adapter authors run the transport conformance suite (`EventTransportConformance` in the `runtime-orchestrator` test jar); every transport passes it. The same jar has the in-process test double, `InProcessEventTransport`, for tests that run without a broker; a host always runs on Kafka. On the double too, a BEST_EFFORT event reaches its subscribers after the call has returned: wait for it |

## Operating

**Metrics** (Prometheus names):

| Area | Metrics |
|---|---|
| Outbox | `brix_outbox_messages{outbox,status}`, `brix_outbox_oldest_pending_age_seconds`, `brix_outbox_relay_waiting`, `brix_outbox_waits_total{outbox,type,code}`. `brix_outbox_relay_last_pass_seconds{outbox}`: when this host's relay last got through a pass or a message of one. It stands still while a call hangs and while every pass fails; the first three stand still then too, so alert on `time()` minus it |
| BEST_EFFORT events | `brix_event_best_effort_dropped_total{type,code}`: events the host gave up on, without a confirmation from Kafka. `brix_event_best_effort_oldest_age_seconds`: how long the host has held its oldest one; more than five minutes means that its queue has stopped |
| Subscriptions | `brix_event_subscription_parked`; `_lag`: the records this host has not read yet, or has read and not finished; `_stalled_age_seconds`: how long the record has been failing that began to first; `_handling_age_seconds`; `_consumer_running`; `_times_stuck`: how often [a handler did not come back](#a-handler-that-does-not-come-back), up to four; `_handling`: the records in its handler now; `_window`: the records this host has read and not finished; `_paused`: 1 while the subscription [pauses](#when-one-event-after-another-fails) on this host, and after 24 hours of that until an event is done; `_parking_unread_age_seconds`: how long this host has not been able to read what the subscription has parked. The partitions it has go on meanwhile, those it gets wait |
| Commands | `brix_command_idempotency_conflicts_total{owner,handler}`: commands that reused a key with other content, a mistake of their sender. A rejection is the owner's answer, not a fault: it is logged as `event=command.rejected` with its code and not counted |
| Cleaning | `brix_messaging_retention_deleted_total`, `_failures_total`, `_last_pass_seconds` |
| Plugins | `brix_module_loaded{module}`: 0 for an optional plugin the host left out, whose messages wait in Kafka (see [A Plugin the Host Leaves Out](./deployment.md#a-plugin-the-host-leaves-out)) |

Kafka's own tools count a subscription's lag from its position, the first unfinished event of each partition, so they count
the finished ones behind it too. `brix_event_subscription_lag` does not.

Subscription readiness is part of the host's health. A subscription that the host has left, since its handler does not come
back, is listed there under `left`, and the host stays UP: other hosts go on, and nothing is wrong with this one. Repair the
plugin, then restart the host.

**A subscription Kafka does not take** holds back no other. The host may have no right to its topic, to its parking topic or
to its consumer group, or its topic may have too few partitions. The host is DOWN then: its health names the subscription
and the reason under `failures`, and the log has them in `event=event.consumer_failed`.
`brix_event_subscription_consumer_running` is 0, so the alert on a consumer that stopped fires too. The host tries again
every 5 seconds: remove the cause, and no restart is needed. The subscription counts as consumed again once it has gone on
for 30 seconds without a failure. Two event types that differ only in `.` and `_` are one name for Kafka, which takes the
first: rename the other one.

**If that subscription is new**, say where it starts before you remove the cause. Otherwise the host that Kafka lets in first
decides, and skips what was sent before that host started. This command of Kafka sets the position; run it with an
administrator's rights and the time at which the first host with the subscription started. The hosts may keep running: they
leave a position that is there alone. While the topic does not exist, or has too few partitions, there is nothing to set:
nobody can send to it, and the events wait in the outbox.

```bash
kafka-consumer-groups --bootstrap-server <broker> --command-config <file with the connection settings> \
  --group brix.subscription.<pluginId>.<handlerId> --topic brix.event.<eventType> \
  --reset-offsets --to-datetime 2026-12-26T09:00:00.000+09:00 --execute
```

For a command the group is `brix.subscription.<pluginId>.command.<handlerId>` and the topic `brix.command.<commandType>`.
Put `brix.infra.kafka.topic-prefix`, if you set it, before both names.

If the subscription has started already and skipped some, stop all hosts that consume it, run the same command and start them
again. Kafka refuses the command while the group has members, and a host that was killed stays one for 45 seconds. What the
subscription has handled since that time it reads again, and its inbox skips it; one without an inbox handles it twice. The
events you get back come after later ones of their key.

**A subscription that pauses** ([When one event after another fails](#when-one-event-after-another-fails)) goes on by
itself once the cause is gone. The log says when it began, with the code of the last failure
(`event=event.subscription_paused`), and when it ended (`event=event.subscription_resumed`). Look for the cause in this
order: the database, a new version of the plugin, a service that the handler calls. If it is none of these, the events
themselves cannot be handled: name the subscription under `brix.outbox.relay.subscriptions-without-pause` and restart
the host. After 24 hours the events are parked as without a pause.

**Messages that wait.** A message the receiving side cannot take now spends no attempt and is not parked yet, so no
parked alert fires: watch `brix_outbox_waits_total`. The messages leave by themselves once the cause is gone. The pauses
between the tries double from `retry-backoff-base`, with jitter, up to a minute, so they leave within about a minute.

When Kafka cannot take a message, its whole type waits until Kafka takes one of its messages again. The relay goes on with
the other types, also those of the same key, and tries one refused type at a time after them. A try that Kafka does not
answer holds the relay up for the publish timeout, so for the same time after it, a minute at most, the other types have the
relay for themselves. They keep leaving however many types wait, but later than usual, and with many waiting types it takes longer
than a minute until the relay sees that Kafka takes one of them again. `code` says why a message waits:

| Code | Cause |
|---|---|
| `KAFKA_ACCESS_DENIED` | An ACL refuses the host, or the brokers refuse its identity |
| `KAFKA_BROKER_UNAVAILABLE` | The brokers cannot take writes now, such as too few in-sync replicas or no leader |
| `KAFKA_SEND_TIMEOUT` | The brokers answered nothing within the publish timeout |
| `KAFKA_TOPIC_UNAVAILABLE` | The host could not prepare the topic, or a production host found brokers without an authorizer ([Rights at the Brokers](./deployment.md#rights-at-the-brokers)) |
| `KAFKA_TOPIC_PARTITIONS` | The topic has fewer partitions than the production profile needs |

A BEST_EFFORT event is not tried again. `brix_event_best_effort_dropped_total` counts it with one of these codes or one
of the next table, and the log names one event per code every 10 seconds at most, in `event=event.best_effort_dropped`.
The count says that the host has no confirmation: Kafka may still take an event it has in hand. While Kafka can take none
of a type, the host drops the type's next events for as long as the last try took, so the other types go on.

| Code | Cause |
|---|---|
| `BEST_EFFORT_QUEUE_FULL` | The host held as many of these events as it may |
| `BEST_EFFORT_HOST_STOPPING` | The host was stopping. Only its log says so (`event=event.best_effort_stopped dropped=N`): by then its metrics cannot be read any more |
| `KAFKA_RECORD_REJECTED`, `KAFKA_TOPIC_INVALID`, `KAFKA_PAYLOAD_INVALID` | Kafka will never take this event, such as a type whose name makes no valid topic |
| `KAFKA_SEND_FAILED`, `BEST_EFFORT_SEND_FAILED` | Any other failure; the log has it |

On the in-process test double only the later messages of its type and key wait for it, with a code such as
`EVENT_SUBSCRIBER_NOT_READY` or `EVENT_OWNER_UNAVAILABLE`. A subscription waits in the same way, key by key, and as a
whole once ten of its messages wait ([it pauses](#when-one-event-after-another-fails)). `brix_event_retries_total`
counts the tries with `code="EVENT_OWNER_UNAVAILABLE"`.

Only the owner is waited for: the plugin has not started yet, the persistence layer says that the database cannot be
reached, or the time ran out while the handler waited for a connection or for a database that did not answer. When it ran
out in anything else, the handler took too long: a failed attempt with `EVENT_HANDLER_TIMED_OUT`, or
`COMMAND_HANDLER_TIMED_OUT`. A service the handler calls may never come back, so that is a failed attempt as well. A host
consumes nothing for a plugin it left out, so no wait begins there: the messages stay in Kafka (see
[A Plugin the Host Leaves Out](./deployment.md#a-plugin-the-host-leaves-out)).

**The limit of a wait.** A message that has been refused for `brix.outbox.relay.max-wait` (24 hours by default) is parked
with the code it waited for, and the parked alert fires. Replay it once the cause is gone. The later messages of its type
and key have not been refused yet: they get a wait of their own and, once the cause is gone, go on ahead of the parked
one. So a long outage parks one message of a type and key per limit. Each host counts its waits in memory, so a restart or
a rebalance starts them again.

Keep the limit below the retention of the event topics, or the host does not start: a record that waited longer would be
gone before it could be parked. The limit says nothing about the records that still wait in Kafka behind it: a
subscription held back for longer than the retention loses those, whatever the limit. A relay that cannot reach Kafka at
all tries nothing, so nothing is parked and that time counts against no wait: `brix_outbox_relay_waiting` shows that.

A record Kafka can never take, such as one too large or one whose topic name the brokers refuse, is parked at once. Any
other send failure spends an attempt.

**Parked messages.** The log has each in `event=event.parked` with its code, and one that its subscription can never
take in `event=event.refused` with the reason, such as the version it carries. A record that is no message at all, also
one whose members are not of the JSON types the runtime writes, such as a tenant written as a string, has only its code,
`EVENT_ENVELOPE_INVALID`. An outbox parks a row that no bus wrote with `OUTBOX_INVALID_ROW`, such as one that names
another plugin as its producer: `event=outbox.parked` has the table, the message id and what is wrong. Sent again it is
parked again. Find out who wrote it, then discard it.

The management port lists parked messages. Every action needs a `reason` and the key of an operator, whom the host's
settings name ([Who may change something](./deployment.md#who-may-change-something)); without one the answer is `401`.
It is recorded in the platform audit, with the operator's name and the reason, before it takes effect, and it is refused
if the audit cannot be written:

| Request | Effect |
|---|---|
| `GET /actuator/outbox` and `GET /actuator/events` | List parked messages, without payloads |
| `POST /actuator/outbox/{eventId}` | Send a parked outbox message again |
| `DELETE /actuator/outbox/{eventId}?reason=…` | Discard a parked outbox message |
| `POST /actuator/outbox/{eventId}/republish` | Send a published message again while the outbox keeps it. A subscription that has it parked leaves it parked: replay it there |
| `POST /actuator/events/{subscription}/{eventId}` | Deliver one parked event to its subscription again |
| `POST /actuator/events/{subscription}` | Replay the subscription's parked events, earliest first, stopping at the first failure |
| `DELETE /actuator/events/{subscription}/{eventId}?reason=…` | Discard a parked event for good: the subscriber's inbox records it first and skips the event when it arrives again. A discarded command is recorded for its sender too, who then reads it as `DISCARDED`. If the subscriber cannot record it, the answer is `409` with `MESSAGE_DISCARD_UNRECORDED` and the message stays parked. One whose content the subscriber's tables can never hold is let go without a record: it could not have been handled either. If it is a command, one with a business key of more than 128 characters, its sender reads `QUEUED` from then on |

A parked event's payload stays in Kafka. Each host lists what is parked for the plugins it runs and reads a record back
only to replay or discard it, so any of them can do either, and its memory does not grow with the size of what is
parked. If Kafka does not give the record back, the request answers `503` with `EVENT_PARKED_UNREADABLE`, the event
stays parked, and you can ask again. A host that has just started reads the parking topics first. A subscription whose
topic it has not read, or cannot read now, is listed under `unread`, and a replay or a discard there answers `503`; while
that is every subscription, the list answers `503` too. A subscription in neither list has nothing parked, as far as the
host has read: while Kafka cannot be reached, the list is as old as the outage. The host lists only the plugins it runs
(see [A Plugin the Host Leaves Out](./deployment.md#a-plugin-the-host-leaves-out)).

A replay takes one of the [places](#what-runs-at-the-same-time) the host has for events. When all of them stay taken for 30
seconds the request answers `503` with `EVENT_HOST_BUSY`, and the event stays parked: ask again. However a replay ends, it
spends no attempt.

```bash
# curl asks for the key of alice
curl -u alice -H 'Content-Type: application/json' -d '{"reason": "the plugin is repaired"}' \
  http://localhost:9081/actuator/events/{subscription}/{eventId}
```

Event ids never change, so subscribers that already applied
an event skip it through their inbox. A replayed message arrives after the messages of its type and key that went on
while it was parked.

The inbox remembers an event for 30 days. Look at your data before you send or replay a message that was parked longer
ago: it may have been applied before it was parked, and would be applied a second time. That happens when a handler
committed and then did not come back, when Kafka took a message without confirming it, and when a replay ended well but
the message could not be taken off the list.

A discard cannot be undone: an event discarded by mistake does not come back when it is republished, so its publisher
has to publish the change anew. A discarded message that its subscription still cannot take, such as one of a version it
refuses, is parked again when it arrives again. A subscription without an inbox remembers neither a discard nor a replay:
such an event can come again after a restart or when its partition moves.

**Retention** (`brix.outbox.relay.retention.*`):
- Published and discarded outbox rows are kept 14 days. A message can be republished during that time.
- Inbox, command idempotency and command outcome records are kept 30 days.
- Endpoint answers are removed once their own retention has passed ([Repeating a call](./endpoints.md#repeating-a-call)).
  The same cleaning does it, so a host that replays results keeps the relay and its retention on.
- Kafka topics keep 7 days, and a message up to 7 days longer, until Kafka deletes the segment that holds it
  (`segment.ms`). Let the broker keep the positions of its consumer groups longer than both together, 15 days for
  example (`offsets.retention.minutes`, 7 days by default): a subscription whose position is gone reads its topic again
  from the oldest event, `event=kafka.group_position_lost` in the log, and one without an inbox then handles events
  twice.
- Do not delete a topic `brix.parked.<pluginId>.<handlerId>`, or `brix.parked.<pluginId>.command.<handlerId>` of a
  command, even one that nothing reads for now: it says that the subscription was registered before. Without it the
  subscription counts as new when it comes back, and skips what waited for it.

The host refuses to start if the inbox retention is shorter than the outbox retention plus the broker's. Parked
messages stay until an operator acts.

**Kafka in production.** Under the `prod` or `production` profile, the host refuses to start unless:
- the clients use TLS with a client certificate, set under `brix.infra.kafka.client.*` (`security.protocol: SSL`,
  `ssl.keystore.*`, `ssl.truststore.*`);
- topics have at least 3 replicas;
- `min.insync.replicas` is at least 2;
- event and command topics have at least 12 partitions (`brix.infra.kafka.events.partitions`). Up to that many hosts
  consume one subscription side by side.

The partitions of a topic decide which partition each key goes to, so a topic keeps the partitions it was created
with. In production an event or command topic that already exists with fewer than 12 is refused once the broker is
reached: the host's health is DOWN, with the refusal under `eventSubscriptions`, the subscriptions to this topic do not
consume, and the outbox keeps the topic's messages without spending attempts. The other topics go on. Raise the partitions
only while nothing of the topic is waiting: let the subscriptions consume what it holds, for example with the hosts of the
previous version, then run `kafka-topics --alter --topic <topic> --partitions 12`. The hosts go on by themselves. Outside
production such a topic is only reported, with `event=kafka.topic_partitions_below_setting`.

The brokers also have to control who may use the topics. A production host asks them, and while they have no authorizer it
sends and consumes nothing, as above for a single topic. [Rights at the Brokers](./deployment.md#rights-at-the-brokers) has
the rights a host needs.

## Do and don't

- Do declare everything in the manifest. Don't use `@KafkaListener`, `KafkaTemplate` or topic names in plugin code.
- Do publish in the unit of work that changes your data. Don't publish from a GET endpoint or after the transaction.
- Do keep handlers deterministic and side-effect free outside your own data. A retried handler runs again until its
  transaction commits.
- Do choose the smallest partition key, and guard rows that two handlers can change. Don't keep state in a handler's
  fields: it handles several events at once.
- Do own your payload records and schemas. Don't depend on another plugin's classes.
- Don't use an event as a command. If you need someone to change their data, send them a command.
- Do send commands with the owner's generated `CommandType` and a business key of what the command is about.
