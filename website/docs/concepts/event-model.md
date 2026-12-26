---
id: event-model
title: Event Model
sidebar_label: Event Model
sidebar_position: 4
---

# Event Model

Plugins never call each other and never share data. They exchange two kinds of messages over one platform chain:

| Message | Means | Receivers |
|---|---|---|
| **Integration event** | A fact that happened in the publisher's data, such as "an order was placed" | Any number of subscribers, each for its own reasons |
| **Command** | A request that the one plugin owning some data changes it, such as "reserve this stock" | Exactly one provider |

Everything about a message is declared in the plugin manifest: its type, payload schema, reliability, who may
publish it and who subscribes. Plugin code only publishes, submits and handles. How a message moves (outbox, relay,
broker, inbox) is the runtime's job, and the host chooses the transport without any plugin changing.

For how to write publishers, subscribers and commands, see [Events and Commands](../guides/events-and-commands.md).
For a working pair of plugins, see the [Event-Driven Plugin Example](../examples/event-driven-plugin.md).

## The envelope

Every message travels in the same canonical envelope, built by the runtime rather than by the plugin:

| Field | Meaning |
|---|---|
| `eventId` / `messageId` | Unique id; it never changes, including on retry, replay or republish |
| `messageKind`, `messageType`, `schemaVersion` | EVENT or COMMAND, the declared type (a Kafka record names it `eventType`, of a command too), and the version of its schema |
| `producerPluginId` | The plugin that published it, bound by the runtime from the publishing code |
| `scope`, `tenantId` | TENANT with its tenant, or PLATFORM with none; the tenant must be one the publishing unit of work reaches |
| `partitionKey` | The key whose order subscribers see within the type (the event's routing key) |
| `traceparent`, `tracestate` | The trace of the call it was sent in, or a new one outside any call |
| `correlationId`, `causationId` | The message's own id, and nothing: the runtime does not pass them on from one message to the next yet |
| `payload` | The JSON the schema describes; in a command's record it stands beside the idempotency key and the user the sender acts for |
| `reliability` | CRITICAL, STANDARD or BEST_EFFORT, from the manifest |

On Kafka the envelope is the record's value. The record's headers carry only the trace.

## Reliability

| Level | Path | Promise |
|---|---|---|
| CRITICAL, STANDARD | Written to the publisher's outbox in the same local transaction as its business change; a relay sends it after the commit | Delivered at least once, and only if the business change committed |
| BEST_EFFORT | Put in a queue of the host's once the unit of work has committed, and sent from there; the call does not wait | No retry and no promise; for signals nothing depends on |

## Delivery and idempotency

At-least-once delivery means a subscriber may receive a message more than once. With a persistent inbox, the runtime
records `(handlerId, eventId)` in the subscriber's own transaction, together with what the handler changed. A
duplicate finds the receipt and is skipped, so each handler applies each event once.

A command is deduplicated twice:
- by its command id, in the provider's inbox;
- by the sender's business idempotency key, in the provider's idempotency table. A second command with a key already
  taken is recorded as a duplicate of the first when its content is the same, and as a conflict when it is not; it
  does not run either way, and its sender reads which
  ([Reading a command's status](../guides/events-and-commands.md#reading-a-commands-status)). A command the owner
  rejects takes no key, so a later command with it runs.

## Ordering

A subscriber sees the events of **one event type with the same partition key** in publish order, one at a time, across
retries and restarts. Nothing else is ordered:
- not events of different types;
- not different keys: a host handles several of them at the same time;
- not two units of work that run at the same time: either one's events may come first. Where that matters, let both read
  the same row, one with a `@Version`, before they publish, and change it: then only one of them commits, and the other
  has to start again;
- not BEST_EFFORT events from different hosts: each host sends its own from a queue;
- not the platform as a whole.

**A parked message is the exception.** While a message is retried, the later messages of its type and key wait for it, and
no others, unless [one message after another fails](../guides/events-and-commands.md#when-one-event-after-another-fails)
or Kafka takes nothing of the type.
Once it is parked, in the publisher's outbox or at a subscription, they go on without it, and if an operator replays it,
it arrives after them.

When one aggregate publishes several event types and a subscriber needs their order, or must not apply a replayed
older event over a newer one, the publisher puts the aggregate's version in each payload and the subscriber ignores
anything older than what it has seen.

The names messages are kept under, such as the plugin's `storageId`, the event types and the handler ids, cannot
change once a plugin runs in production; see
[Identifiers you cannot change after go-live](../guides/events-and-commands.md#identifiers-you-cannot-change-after-go-live).

## Contracts and versions

- **One publisher.** Each event type has exactly one publishing plugin. Subscribers name it with
  `publisherPolicyRef: <pluginId>-owner`, and the runtime checks it at startup.
- **Versioned schemas.**
  - Each payload has a versioned JSON schema in the publisher's artifact (`brix://schemas/<plugin>/<name>/<version>`).
  - Subscribers accept a `schemaRange`, a
    [version range](../guides/plugin-development.md#versions-and-version-ranges). A message outside it is parked
    rather than misread.
  - Compatible changes add optional fields in a minor version. Breaking changes need a new major version that
    subscribers opt into.
- **Startup checks.** The runtime refuses, at startup, a plugin whose declarations do not resolve:
  - an unknown policy;
  - a missing schema file;
  - a subscription without its handler.

## Tenancy

- A TENANT message is handled in its tenant, and a PLATFORM message in no tenant.
- An event is made with the tenant it belongs to, and a command takes the tenant of the current call. The runtime
  refuses either when the publisher's unit of work does not reach that tenant: a plugin cannot publish into a tenant it
  is not working in.

## Failures

| Situation | What happens |
|---|---|
| A command's handler rejects it with a `BrixException` of category `INVALID`, `DENIED`, `NOT_FOUND` or `CONFLICT` | Its writes and the inbox receipt roll back. The owner then records the command and the rejection with its code, in a transaction of its own. The command is not retried or parked, and its sender reads `REJECTED`. |
| The handler fails in any other way, or does not finish by its deadline | Its writes and the inbox receipt roll back. Its statements stop at the deadline, and a handler that returns after it does not commit. The message is retried with exponential backoff and jitter. A handler that has not returned five seconds after its deadline is not called again: its message is parked at once. |
| Retries run out, or a permanent error (undecodable payload, unsupported schema) | The message is **parked**. The later messages of its type and key go on. |
| The subscriber's database is down, the subscriber is not started, or the broker is unreachable | The message waits without using up attempts, and goes on when the cause is gone. |
| Ten different messages of a subscription in a row are not done | The subscription pauses on that host. One message at a time is tried, after 5 seconds at first and a minute at most, until one is done. See [When one event after another fails](../guides/events-and-commands.md#when-one-event-after-another-fails). |

Operators handle parked messages on the host's management port:
- list them;
- replay them, one at a time or a whole subscription's;
- discard one for good: its subscriber skips it when it arrives again;
- republish a published message while the publisher's outbox still keeps it.

Each action records the operator and the reason in the platform audit before it takes effect.

## New subscriptions and retention

A subscription starts at the moment it is first registered; it does not receive older messages. History comes from
republishing messages that are still in the outbox. By default:

| Data | Kept for |
|---|---|
| Published and discarded outbox messages | 14 days |
| Inbox, command idempotency and command outcome records | 30 days |
| The broker's topics | 7 days |

The host refuses to start if the inbox retention is shorter than the outbox retention plus the broker's. Parked
messages stay until an operator acts.

## Transports

- **Kafka**, the transport of every host and the default of `brix.outbox.relay.transport`:
  - one topic per event type, `brix.event.<type>`, and per command type, `brix.command.<type>`;
  - one consumer group per subscription;
  - a compacted parking topic per subscription.
- **In-process**, a test double for automated tests only: the relay hands messages directly to subscribers in the
  same process. `InProcessEventTransport` ships in the `runtime-orchestrator` test jar, never in a host. A test
  registers it as the `OutboxTransport` bean and sets `brix.outbox.relay.transport=in-process`. A host set to
  `in-process` does not start, and says why.

Both pass the same conformance suite and give the same guarantees, so a plugin tested on the double behaves the same
on Kafka. Run your host on Kafka locally too, as in production.

A host moves messages only with its relay on: `brix.outbox.relay.enabled=true`. A plugin that publishes or subscribes to
an event, or requires or provides a command, does not run without it. If the plugin is required the host does not start;
if it is optional the host leaves it out with a warning. Either way the log names the messages and the setting.

In production the Kafka adapter requires:
- TLS with a client certificate;
- at least three replicas;
- two in-sync replicas;
- brokers that control who may use the topics ([Rights at the Brokers](../guides/deployment.md#rights-at-the-brokers)).
