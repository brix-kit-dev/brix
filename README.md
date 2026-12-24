<p align="center">
  <img src="./assets/brix-logo.png" alt="Brix Logo" width="280">
</p>

<h1 align="center">Brix Framework</h1>

<p align="center">
  <strong>A Runtime Shell framework for building modular, pluggable enterprise applications with zero infrastructure dependencies</strong>
</p>

<p align="center">
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue?style=flat-square" alt="License"></a>
  <a href="https://www.npmjs.com/package/@brix-sdk/runtime-sdk-api-web"><img src="https://img.shields.io/npm/v/@brix-sdk/runtime-sdk-api-web?style=flat-square&logo=npm&label=npm" alt="npm"></a>
  <a href="https://www.npmjs.com/package/@brix-sdk/platform-shared"><img src="https://img.shields.io/npm/v/@brix-sdk/platform-shared?style=flat-square&logo=npm&label=platform" alt="platform"></a>
  <img src="https://img.shields.io/badge/TypeScript-5.0-3178C6?style=flat-square&logo=typescript&logoColor=white" alt="TypeScript">
  <img src="https://img.shields.io/badge/Java-17+-ED8B00?style=flat-square&logo=openjdk&logoColor=white" alt="Java">
  <img src="https://img.shields.io/badge/Node.js-18+-339933?style=flat-square&logo=node.js&logoColor=white" alt="Node.js">
</p>

<p align="center">
  <a href="https://github.com/brix-kit-dev/brix">Documentation</a> |
  <a href="website/docs/getting-started/introduction.md">Getting Started</a> |
  <a href="#quick-start">Quick Start</a> |
  <a href="https://github.com/brix-kit-dev/brix/issues">Community</a>
</p>

---

## Why Brix?

Brix implements the **Runtime Shell Architecture** (v1.0.0), enabling you to build enterprise applications with:

| Feature | Description |
|---------|-------------|
| **Plugin Architecture** | Build self-contained business modules that work anywhere |
| **Capability Contract** | Zero infrastructure dependencies in your plugins |
| **Module Federation** | First-class micro-frontend support with shared runtime |
| **Ultra-Thin Host** | Pure configuration-driven assembly, zero business logic |
| **Event-Driven** | Loose coupling through governed event bus |
| **Multi-Platform** | Web, Mobile (React Native), and Backend (Java/Spring) |

## Architecture

```
+----------------------------------------------------------------------+
|  Layer 3: Host (Ultra-Thin Assembly Shell)                           |
|  -> Pure configuration: pom.xml + YAML + Boot class (< 30 lines)     |
+----------------------------------------------------------------------+
|  Layer 2: Capability Layer                                           |
|  -> 2A: Contracts (runtime-sdk-api) - Pure interfaces                |
|  -> 2B: Shared Runtime (@brix-sdk/shared-runtime-web)                |
|  -> 2C: Implementations (infra-adapters, platform-commons)           |
+----------------------------------------------------------------------+
|  Layer 1: Plugins (Business Modules)                                 |
|  -> Only depends on Layer 2A Capability Contracts                    |
+----------------------------------------------------------------------+
|  Layer 0: Infrastructure (Hidden from plugins)                       |
|  -> Kafka, Redis, PostgreSQL, MinIO, etc.                            |
+----------------------------------------------------------------------+
```

**Key Constraints:**
- Plugins depend ONLY on capability contracts (Layer 2A)
- No Kafka/Redis/HTTP client code in plugins
- Plugins reach each other only through typed queries, commands and events
- Host contains zero implementation code

## Packages

| Package | Description | Layer |
|---------|-------------|-------|
| `io.brix:runtime-sdk-api`, `@brix-sdk/runtime-sdk-api-web` | The contracts plugins compile against | 2A |
| `io.brix:runtime-orchestrator`, `@brix-sdk/runtime-orchestrator-web` | The runtime: loads the plugins and runs their handlers | 2B |
| [`infra-adapters`](packages/@brix/infra-adapters) | The adapters, such as Kafka, PostgreSQL, Redis and MinIO | 2C |
| [`platform-commons`](packages/@brix/platform-commons) | The platform's own modules: sign-in, tenants, audit, administration | 2C |
| [`platform-devtools`](packages/@brix/platform-devtools) | Architecture guard, lint rules and the scaffold `create-brix` | Tools |

## Quick Start

### Prerequisites

- **Node.js** >= 18.0.0 and **pnpm** >= 8.0.0
- **Java** 17+ and **Maven** 3.8+

### Create Your First Plugin

```bash
# Install the CLI
pnpm add -g @brix-sdk/create-brix

# Create a new plugin: its api, core and server modules, its manifest and its entry point
create-brix phase7 plugin my-plugin

# Build it and run its architecture tests
cd app-my-plugin
mvn verify
```

### Plugin Code Example

A plugin binds a handler to each endpoint, query, command, event and task its manifest declares. The runtime creates the
handlers with the capabilities the manifest names:

```java
public final class SampleOrdersPlugin implements BrixPlugin {

    @Override
    public void configure(PluginBootstrapContext bootstrap) {
        bootstrap.bindEndpointHandlerFactory("sample-orders.place.v1", context -> new PlaceOrder(new OrderPlacement(
            context.require(PersistenceCapability.class),
            context.require(EventBusCapability.class),
            context.require(IdGeneratorCapability.class),
            Clock.systemUTC())));
    }

    // onStart, onStop and health
}
```

The [sample plugins](packages/@brix/samples) show the rest: two plugins that exchange events, queries and commands.

### Build from Source

```bash
# Clone the repository
git clone https://github.com/brix-kit-dev/brix.git
cd brix

# Install frontend dependencies
pnpm install
pnpm build

# Build Java modules
mvn clean install
```

## Documentation

| Document | Description |
|----------|-------------|
| [Runtime Shell](website/docs/concepts/runtime-shell.md) | What the Runtime Shell is and how its layers fit |
| [Plugin Development Guide](website/docs/guides/plugin-development.md) | Step-by-step plugin creation tutorial |
| [Capability Contract](website/docs/concepts/capability-contract.md) | How plugins reach the platform through capabilities |
| [Architecture Guard](website/docs/guides/architecture-guard.md) | 13 red-line rules and ArchUnit tests |

## Contributing

We welcome contributions! Please see our [Contributing Guide](CONTRIBUTING.md) for details.

- [Report a Bug](https://github.com/brix-kit-dev/brix/issues/new?template=bug_report.md)
- [Request a Feature](https://github.com/brix-kit-dev/brix/issues/new?template=feature_request.md)
- [Browse open issues](https://github.com/brix-kit-dev/brix/issues)

## Community

Join our community to get help, share ideas, and contribute:

- **[Issues](https://github.com/brix-kit-dev/brix/issues)** - Ask questions and share ideas
- **[brix.kit.dev@gmail.com](mailto:brix.kit.dev@gmail.com)** - Contact & report security vulnerabilities

## Further Reading

- [Security Policy](SECURITY.md) - How to report vulnerabilities
- [Code of Conduct](CODE_OF_CONDUCT.md) - Community guidelines
- [Changelog](packages/@brix/runtime-sdk/CHANGELOG.md) - Version history

## License

[Apache License 2.0](LICENSE) - see the LICENSE file for details.

---

<p align="center">Made by the Brix Community</p>
