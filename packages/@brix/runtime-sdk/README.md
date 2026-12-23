# Brix Runtime SDK

> Version: 3.0.0-SNAPSHOT  
> License: Apache License 2.0  
> Naming strategy: Maven coordinates use the `io.brix` brand, while Java packages remain implementation-neutral under `io.runtime.*`

---

## Architecture Position

The Runtime SDK is the contract-first core of the Brix Runtime Shell architecture. It defines the capability interfaces that plugins may depend on, plus the manifest and orchestration modules needed to bootstrap and govern runtime behavior.

```text
Layer 3: Host Assembly Layer                 <- assembles implementations around this repository
        �?
Layer 2C: Capability Implementation Layer    <- infra-adapters and platform-commons
        �?implements
Layer 2A / 2B: Contracts and Shared Runtime  <- this repository is centered here
        �?only dependency allowed for plugins
Layer 1: Plugin Layer                        <- depends only on API contracts
```

### Architectural Guardrails

| Rule | Description |
|------|-------------|
| API packages must not depend on implementation modules | No dependency on infra-adapters, platform-commons, or business code |
| Plugins depend on contracts only | Plugin code stays portable across Hosts |
| Infrastructure details stay outside plugin code | No Kafka, Redis, JDBC, or raw HTTP client coupling in plugins |
| Runtime requirements are declared, not hard-wired | Manifests and configuration drive assembly |

---

## Repository Layout

```text
runtime-sdk/
├── runtime-sdk-api/          # Java plugin SPI and capability contracts
├── runtime-manifest/         # Java manifest parsing and validation
├── runtime-orchestrator/     # Java lifecycle orchestration and event routing
├── runtime-sdk-api-web/      # Web capability contracts and shared frontend types
├── runtime-manifest-web/     # Web manifest parsing and validation
├── runtime-orchestrator-web/ # Web runtime orchestration
├── runtime-sdk-react/        # React bindings for the web runtime
└── runtime-sdk-api-mobile/   # Mobile capability contracts
```

## Naming Conventions

| Dimension | Convention | Notes |
|-----------|------------|-------|
| Maven GroupId | `io.brix` | Open-source package namespace |
| Maven ArtifactId | `runtime-sdk-api`, `runtime-orchestrator`, `runtime-manifest` | Purpose-driven artifact naming |
| Java packages | `io.runtime.sdk.*`, `io.runtime.manifest.*`, `io.runtime.orchestrator.*` | Neutral implementation naming |
| npm scope | `@brix` | Shared frontend package namespace |

### Java Modules

| Module | Responsibility | Notes |
|--------|----------------|-------|
| `runtime-sdk-api` | the plugin SPI and the capability contracts | primary dependency for Java plugins |
| `runtime-manifest` | manifest parsing and validation | keeps runtime requirements declarative |
| `runtime-orchestrator` | module registration, lifecycle management, event routing | used by Host-side assembly |

### Web Modules

| Module | Responsibility | Notes |
|--------|----------------|-------|
| `@brix-sdk/runtime-sdk-api-web` | web capability contracts and shared types | primary dependency for web plugins |
| `@brix-sdk/runtime-manifest-web` | manifest parsing and validation | supports declarative plugin loading |
| `@brix-sdk/runtime-orchestrator-web` | runtime composition and plugin lifecycle | used by web Hosts |
| `@brix-sdk/runtime-sdk-react` | React integration helpers and providers | binds capability access into React applications |

### Mobile Module

| Module | Responsibility | Notes |
|--------|----------------|-------|
| `@brix-sdk/runtime-sdk-api-mobile` | mobile capability contracts and shared types | primary dependency for mobile plugins |

---

## Quick Start

### Java Plugin Dependency

```xml
<dependency>
        <groupId>io.brix</groupId>
        <artifactId>runtime-sdk-api</artifactId>
        <version>3.0.0-SNAPSHOT</version>
</dependency>
```

### Web Plugin Dependency

```bash
pnpm add @brix-sdk/runtime-sdk-api-web
```

### Example Java Plugin

A plugin's server artifact names one `BrixPlugin` in `META-INF/services/io.runtime.sdk.plugin.BrixPlugin`. The plugin
binds a factory for each handler its manifest declares, and the runtime creates the handlers after `onStart`:

```java
public final class MyPlugin implements BrixPlugin {

    private volatile BrixHealth health = BrixHealth.down("not started");

    @Override
    public void configure(PluginBootstrapContext bootstrap) {
        bootstrap.bindEventHandlerFactory("my-plugin.prepare-shipment.v1",
            context -> new PrepareShipment(context.require(PersistenceCapability.class)));
    }

    @Override
    public void onStart(PluginContext context) {
        health = BrixHealth.up();
    }

    @Override
    public void onStop() {
        health = BrixHealth.down("stopped");
    }

    @Override
    public BrixHealth health() {
        return health;
    }
}
```

`META-INF/brix/plugin-manifest.yaml` declares everything the plugin uses and offers: its capabilities, endpoints,
queries, commands, events, tasks and data. The [samples](../samples) are two complete plugins, and the
[backend development guide](../../../website/docs/guides/backend-development.md) explains each part.

---

## Core Capabilities

| Capability | Interface | Purpose |
|------------|-----------|---------|
| Event bus | `EventBusCapability` | publish the plugin's integration events |
| State store | `StateStoreCapability` | abstract key-value or durable state access |
| Auth context | `AuthContextCapability` | current principal, tenant, and permission information |
| Observability | `ObservabilityCapability` | logging, metrics, and tracing hooks |
| Config store | `ConfigStoreCapability` | runtime configuration access |
| Resilience | `ResilienceCapability` | retry, circuit breaker, and degradation support |
| Locking | `LockCapability` | distributed locking support when required |
| Scheduling | `SchedulingCapability` | runtime-driven task scheduling |

---

## Build

```bash
mvn clean install
```

## License

Apache License 2.0. See [LICENSE](LICENSE) for details.
