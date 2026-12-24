---
id: runtime-shell
title: Runtime Shell
sidebar_label: Runtime Shell
sidebar_position: 1
---

# Runtime Shell

The **Runtime Shell** is the core abstraction of Brix Framework. It represents the set of **Capability Contracts** that plugins depend on, completely decoupling business logic from infrastructure.

## What is Runtime Shell?

Runtime Shell is NOT:
- ❌ A framework you install
- ❌ A middleware process
- ❌ A library with implementation code

Runtime Shell IS:
- ✅ A set of interface contracts (Capability Contracts)
- ✅ Assembled by different Hosts with different implementations
- ✅ The "runtime environment" your plugins depend on

```mermaid
graph LR
    subgraph "Runtime Shell (Interfaces)"
        E[EventBusCapability]
        S[StateStoreCapability]
        H[HttpCapability]
        A[AuthCapability]
    end
    
    subgraph "Your Plugin"
        P[Business Logic]
    end
    
    P --> E
    P --> S
    P --> H
    P --> A
```

## Design Constraint #1

> **Runtime Shell is a capability model, not a concrete system.**

This is the foundational constraint. Your plugins don't know (or care):
- How an event travels from the plugin's outbox to a subscriber
- Which store keeps the values under a key
- Whether a capability is the host's adapter or a test's mock

## How It Works

### 1. Plugin Code

Your plugin requests capabilities from the Runtime Shell:

```typescript
// Frontend plugin, in a component; the hooks come from @brix-sdk/runtime-sdk-react
const eventBus = useEventBus();
const http = useHttp();
```

```java
// Backend plugin: a handler factory asks its context for what the manifest declares
bootstrap.bindEndpointHandlerFactory(PLACE_ORDER, context -> new PlaceOrder(
    context.require(EventBusCapability.class)));
```

### 2. Host Assembly

The Host decides which implementations there are, by the adapters among its dependencies:

```xml
<!-- StateStoreCapability and LockCapability, on Redis -->
<dependency>
    <groupId>io.brix</groupId>
    <artifactId>infra-adapter-redis</artifactId>
    <version>3.2.0</version>
</dependency>
```

[Host Assembly](./host-assembly.md) lists the adapters and the settings a host needs.

### 3. Runtime Resolution

At runtime, the plugin asks for a capability and gets the Host's implementation:

```mermaid
sequenceDiagram
    participant P as Plugin
    participant RS as Runtime Shell
    participant H as Host
    participant A as Adapter
    
    P->>RS: context.require(StateStoreCapability)
    RS->>H: which bean implements it?
    H->>A: RedisStateStoreCapability
    A-->>P: StateStoreCapability instance
```

## Key Benefits

### 1. Portability

The same plugin code runs on any host that has an adapter for what its manifest requires, and in a unit test on mocks.

### 2. Testability

```java
@Test
void publishesAnEventWhenAnOrderIsComplete() {
    EventBusCapability events = mock(EventBusCapability.class); // no Kafka needed

    new OrderService(orders, events).complete(1001L);

    verify(events).publishIntegration(any(OrderCompleted.class));
}
```

### 3. Governance

Architecture Guard ensures plugins NEVER bypass the Runtime Shell:

```java
@AnalyzeClasses(locations = ModuleClasses.class)
class ArchitectureTest {

    @ArchTest
    static final ArchTests rules = BrixArchitectureRules.pluginProfile();
}
```

## Available Capabilities

| Capability | Description | Layer |
|------------|-------------|-------|
| `EventBusCapability` | Publishes the events the plugin declares; in the browser, also hears those of other plugins' pages | 2A |
| `StateStoreCapability` | Key-value state storage | 2A |
| `ConfigStoreCapability` | The configuration values of the front end | 2A |
| `AuthCapability` | The current caller and its tenant | 2A |
| `HttpCapability` | The front end's HTTP client, for this host's own API | 2A |
| `ExternalHttpCapability` | Calls from the backend to the external services the manifest declares | 2A |
| `ObservabilityCapability` | Metrics, tracing, logging | 2A |
| `PersistenceCapability` | The plugin's own repositories and units of work | 2A |

## Runtime Shell vs Traditional DI

| Aspect | Traditional DI | Runtime Shell |
|--------|---------------|---------------|
| **Scope** | Classes within single app | Cross-plugin, cross-deployment |
| **Configuration** | Code-based wiring | YAML/Host-driven assembly |
| **Constraint Enforcement** | None | Architecture Guard red-lines |
| **Deployment Mode Awareness** | No | Yes (Standalone/Embedded) |

## Next Steps

- [Capability Contract](./capability-contract) - Deep dive into each capability
- [Host Assembly](./host-assembly) - How hosts assemble capabilities
- [Architecture Layers](./architecture-layers) - Full layer breakdown
