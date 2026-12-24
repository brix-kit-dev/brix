---
id: faq
title: Frequently Asked Questions
sidebar_label: FAQ
---

# Frequently Asked Questions

## General

### What is Brix Framework?

Brix is a **Runtime Shell Architecture** framework that provides infrastructure capabilities to business plugins through well-defined contracts. It enables building maintainable enterprise applications where plugins remain isolated from infrastructure details.

### Why is it called "Runtime Shell"?

The "shell" metaphor describes how the runtime wraps plugins and provides all infrastructure capabilities (database, cache, messaging, etc.) through standardized interfaces. Plugins live inside this protective shell and never directly interact with infrastructure.

### How does Brix compare to traditional architectures?

| Aspect | Traditional | Brix Runtime Shell |
|--------|-------------|-------------------|
| Infrastructure | Direct dependency | Capability contracts |
| Plugin coupling | Tightly coupled | Isolated |
| Testing | Integration tests | Unit tests |
| Migration | Full replacement | Adapter swap |
| Learning curve | Per-library | Contract-based |

### What programming languages does Brix support?

- **Backend**: Java 17+ (Spring Boot 4.x)
- **Frontend**: TypeScript (React 18+)

---

## Architecture

### What are the layers in Brix?

| Layer | Holds |
|---|---|
| 1, plugins | The business modules. They depend on layer 2A only |
| 2A, contracts | The SDK: capabilities, handlers, events (`runtime-sdk-api`, `runtime-sdk-api-web`) |
| 2B, runtime | Loads the plugins and runs their handlers (`runtime-orchestrator`) |
| 2C, implementations | The adapters and the platform's own modules (`infra-adapters`, `platform-commons`) |
| 3, host | Puts them together: dependencies and configuration, no business code |

See [Architecture Layers](./concepts/architecture-layers.md).

### Why can't plugins depend on each other?

A plugin that uses another one's classes or tables can only be built, deployed and changed together with it. A plugin
uses at most another one's contracts, its `-api` artifact: it reads through a [typed query](./guides/queries.md), asks
for a change with a [command](./guides/events-and-commands.md#commands), and learns what happened from an
[event](./guides/events-and-commands.md).

### What is the "ultra-thin host" principle?

The host module should contain **zero business logic**. It only:
- Configures which adapters to use
- Starts the application
- Provides build metadata

If you're adding code to the host, you're likely violating architecture.

### How do adapters work?

An adapter implements a capability's interface, and is a Spring bean of the host. Its class carries the annotation the
runtime finds it by:

```java
@Capability(type = StateStoreCapability.class, name = "redis-state-store", level = CapabilityLevel.CORE)
public class RedisStateStoreCapability implements StateStoreCapability {
    ...
}
```

The host names the adapter among its dependencies. A plugin only knows the interface and declares it in its manifest;
see [Capability Contract](./concepts/capability-contract.md).

---

## Development

### How do I create a new plugin?

```bash
pnpm add -g @brix-sdk/create-brix
create-brix phase7 plugin my-plugin
```

This makes the `api`, `core` and `server` modules, the manifest and the entry point. See
[Create Your First Plugin](./getting-started/create-first-plugin.md).

### How do I add a new capability?

A plugin adds none: the platform governs which capabilities there are. What a plugin needs of another plugin is a
[typed query](./guides/queries.md) or a [command](./guides/events-and-commands.md#commands). A third party's API is an
[external service](./guides/external-services.md) its manifest declares.

### How do I test my plugin?

Domain services and handlers are plain classes with constructor arguments. A unit test creates them with Mockito mocks
of the plugin's repositories and of the capabilities; no Spring context and no runtime are involved:

```java
class ReservationServiceTest {

    private final ReservationRepository repository = mock(ReservationRepository.class);
    private final EventBusCapability events = mock(EventBusCapability.class);
    private final IdGeneratorCapability ids = mock(IdGeneratorCapability.class);
    private final ReservationService service = new ReservationService(repository, events, ids, Clock.systemUTC());

    @Test
    void createsAPendingReservationWithAGeneratedId() {
        when(ids.generate()).thenReturn("1001");
        when(repository.save(any(Reservation.class))).thenAnswer(call -> call.getArgument(0));

        Reservation result = service.create(42L, "customer-1", "room-101",
            LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 3));

        assertThat(result.getId()).isEqualTo(1001L);
        assertThat(result.getStatus()).isEqualTo(ReservationStatus.PENDING);
        verifyNoInteractions(events);
    }
}
```

For handlers, units of work and end-to-end tests, see
[Testing](./guides/backend-development.md#testing) in the Backend Development Guide.

### How do I handle database migrations?

Put Flyway scripts for the plugin's business tables in its server module and name their folder in the manifest:

```yaml
data:
  storageId: my_plugin
  migrationLocation: db/migration/my-plugin
```

The runtime runs them before the plugin starts; see
[Migrations](./guides/backend-development.md#migrations).

---

## Frontend

### Why do I import React from shared-runtime?

Shared-runtime ensures all plugins use the same React instance, preventing multiple-React errors:

```typescript
// ✅ Correct
import { React, useState } from '@brix-sdk/shared-runtime-web/react';

// ❌ Wrong - causes multiple React instances
import React from 'react';
```

### How does HttpCapability work in the browser?

`useHttp()` gives a component the host's HTTP client, an `HttpCapability`:

```typescript
import { useHttp } from '@brix-sdk/runtime-sdk-react';

const http = useHttp();

// GET request
const orders = await http.get<Order[]>('/api/orders');

// POST request
const newOrder = await http.post<Order>('/api/orders', {
    customerId: '123',
    items: [{ productId: 'abc', quantity: 2 }]
});
```

### What is the View → ViewModel → Repository pattern?

A unidirectional data flow pattern:

1. **View**: Pure React components (rendering only)
2. **ViewModel**: Custom hooks for state and logic
3. **Repository**: Data access through capabilities

```typescript
// Repository
class OrderRepository {
    constructor(private http: HttpCapability) {}
    async getOrders() { return this.http.get<Order[]>('/api/orders'); }
}

// ViewModel
function useOrders() {
    const [orders, setOrders] = useState<Order[]>([]);
    const repo = useOrderRepository();
    
    useEffect(() => { repo.getOrders().then(setOrders); }, []);
    return { orders };
}

// View
function OrderList() {
    const { orders } = useOrders();
    return <ul>{orders.map(o => <li key={o.id}>{o.name}</li>)}</ul>;
}
```

---

## Deployment

### How do I deploy to production?

The host is a Spring Boot application with the plugins among its dependencies. Build it with `mvn clean package` and run
its jar, or the image made from it. See [Deployment](./guides/deployment.md).

### How do I switch infrastructure?

Change the adapter in the host's `pom.xml` and its settings in the host's `application.yml`. No plugin changes, since
none knows the adapter. Events go over Kafka and data is kept in PostgreSQL; there is no other adapter for either.

### How do I configure adapters?

Under `brix.infra` in the host's `application.yml`, with the values from the environment:

```yaml
brix:
  infra:
    kafka:
      enabled: true
      bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:9092}
    otel:
      enabled: false
```

---

## Troubleshooting

### Architecture Guard test failed

Check which rule failed and fix the violation:

```
Architecture Violation: Rule 'no classes in plugin should depend on Kafka' was violated:
    Class com.example.OrderService imports org.apache.kafka.clients.producer.KafkaProducer
```

**Fix**: Use EventBusCapability instead of direct Kafka imports.

### "Multiple React instances" error

Ensure you import from shared-runtime:

```typescript
// Change this:
import { useState } from 'react';

// To this:
import { useState } from '@brix-sdk/shared-runtime-web/react';
```

### "Capability not found" error

1. Check that the plugin's manifest lists the capability under `capabilities.required` or `capabilities.optional`, by
   the full name of its interface, such as `io.runtime.sdk.capability.PersistenceCapability`.
2. Check that the host has an adapter for it. A plugin whose required capability is missing does not start.
3. Take the capability from the `PluginContext` that each handler factory receives:

```java
bootstrap.bindEndpointHandlerFactory("order.place",
    context -> new PlaceOrderHandler(context.require(PersistenceCapability.class)));
```

The runtime puts nothing into a plugin's class by itself: an `@Autowired` member stays empty.

### Plugin events not received

1. Check that the subscription's `eventType` equals the publisher's `events.publishes[].eventType` and that its
   `publisherPolicyRef` is `<publisher pluginId>-owner`; the runtime refuses a mismatch at startup.
2. Check that `schemaRange` contains the published version; an event outside it is parked. A
   [range](./guides/plugin-development.md#versions-and-version-ranges) takes a prerelease such as `1.1.0-rc.1` only
   when it names one of the same release.
3. Check that `configure(...)` binds a factory for the subscription's `handlerId` with
   `bootstrap.bindEventHandlerFactory(...)`, and that the handler class names its payload type
   (`implements EventHandler<OrderPlaced>`).
4. A subscription starts when it is first registered and does not receive older events.
5. Look at `GET /actuator/events` on the management port for parked events and their error codes.

See [Events and Commands](./guides/events-and-commands.md).

---

## Contributing

### How do I contribute to Brix?

See [CONTRIBUTING.md](https://github.com/brix-kit-dev/brix/blob/main/CONTRIBUTING.md) for:
- Code style guidelines
- PR requirements
- Architecture decisions process

### Where do I report bugs?

Create an issue on GitHub: https://github.com/brix-kit-dev/brix/issues

### How do I propose a new feature?

1. Open a Discussion on GitHub
2. Get feedback from maintainers
3. Submit an RFC if approved
4. Implement and submit PR
