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

### What are the 5 layers in Brix?

1. **Layer 0 (Host)**: Ultra-thin application entry point
2. **Layer 1 (Runtime)**: Capability loading and binding
3. **Layer 2 (Adapters)**: Infrastructure implementations (2A/2B/2C)
4. **Layer 3 (Contracts)**: Capability interfaces (SDK)
5. **Layer 4 (Plugins)**: Business logic

### Why can't plugins depend on each other?

Cross-plugin dependencies create tight coupling that makes independent deployment impossible. Plugins communicate via **Integration Events** through the EventBusCapability, maintaining loose coupling.

### What is the "ultra-thin host" principle?

The host module should contain **zero business logic**. It only:
- Configures which adapters to use
- Starts the application
- Provides build metadata

If you're adding code to the host, you're likely violating architecture.

### How do adapters work?

Adapters implement capability contracts. The runtime binds adapters based on configuration:

```java
// Capability contract (Layer 3)
public interface CacheCapability {
    <T> Optional<T> get(String key, Class<T> type);
    void set(String key, Object value, Duration ttl);
}

// Redis adapter (Layer 2A)
@Adapter
public class RedisCacheAdapter implements CacheCapability {
    private final RedisTemplate<String, Object> redis;
    
    @Override
    public <T> Optional<T> get(String key, Class<T> type) {
        return Optional.ofNullable(type.cast(redis.opsForValue().get(key)));
    }
}
```

---

## Development

### How do I create a new plugin?

```bash
# Using Maven archetype
mvn archetype:generate \
  -DarchetypeGroupId=io.brix \
  -DarchetypeArtifactId=plugin-archetype \
  -DgroupId=com.example \
  -DartifactId=my-plugin
```

Or manually create the package structure:
```
my-plugin/
├── core/          # Business logic
├── shared/        # Types and DTOs
├── web/           # Frontend (optional)
└── pom.xml
```

### How do I add a new capability?

1. Define the interface in `runtime-sdk-api`:
   ```java
   public interface MyCapability extends Capability {
       void doSomething();
   }
   ```

2. Create adapter in `infra-adapters`:
   ```java
   @Adapter
   public class MyCapabilityAdapter implements MyCapability {
       @Override
       public void doSomething() { /* implementation */ }
   }
   ```

3. Register in configuration:
   ```java
   @Configuration
   public class MyCapabilityConfig {
       @Bean
       public MyCapability myCapability() {
           return new MyCapabilityAdapter();
       }
   }
   ```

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
import { React, useState } from '@brix/shared-runtime-web';

// ❌ Wrong - causes multiple React instances
import React from 'react';
```

### How does HttpCapability work in the browser?

HttpCapability provides type-safe API calls:

```typescript
const http = useCapability(HttpCapability);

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

Build the host with all plugins:

```bash
cd enterprise-host
mvn clean package -Pprod

# Docker
docker build -t brix-app .
docker run -p 8080:8080 brix-app
```

### How do I switch infrastructure?

Change adapter dependencies in the host's pom.xml:

```xml
<!-- From Redis to Memcached -->
<dependency>
    <groupId>io.brix</groupId>
    <artifactId>infra-adapter-memcached</artifactId>
</dependency>

<!-- From PostgreSQL to MySQL -->
<dependency>
    <groupId>io.brix</groupId>
    <artifactId>infra-adapter-mysql</artifactId>
</dependency>
```

No plugin code changes required!

### How do I configure adapters?

Use `application.yml` or environment variables:

```yaml
brix:
  adapters:
    cache:
      type: redis
      redis:
        host: ${REDIS_HOST:localhost}
        port: ${REDIS_PORT:6379}
    database:
      type: postgresql
      postgresql:
        url: ${DATABASE_URL}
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
import { useState } from '@brix/shared-runtime-web';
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

See [CONTRIBUTING.md](https://github.com/nickmao/brix/blob/main/CONTRIBUTING.md) for:
- Code style guidelines
- PR requirements
- Architecture decisions process

### Where do I report bugs?

Create an issue on GitHub: https://github.com/nickmao/brix/issues

### How do I propose a new feature?

1. Open a Discussion on GitHub
2. Get feedback from maintainers
3. Submit an RFC if approved
4. Implement and submit PR
