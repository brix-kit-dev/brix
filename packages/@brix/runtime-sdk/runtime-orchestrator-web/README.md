# @brix-sdk/runtime-orchestrator-web

> Starts a Brix web host from its composition.

## Overview

A web host declares in its composition what it is made of: the capabilities it needs and the routes and menus it
publishes. This package checks the composition, registers the capabilities and starts the runtime.

| Export | What it does |
|--------|--------------|
| `bootstrapFrontendHost` | Checks the composition, starts the runtime and answers the routes and menus to publish |
| `validateFrontendHostComposition` | Only checks a composition and answers what is wrong with it |
| `publishFrontendRouteSnapshot` | Answers the routes and menus of a composition, for a signed-in user when one is given |
| `WebUIRuntime`, `PluginManager`, `CapabilityRegistryImpl`, `CapabilityAssembler` | The runtime behind the bootstrap |
| `GovernanceEnforcer` | The host's limits on capabilities, events and the user interface |

The routes come from the composition and from nowhere else. The package asks no server which plugins exist or where
their code lies.

## Installation

```bash
npm install @brix-sdk/runtime-orchestrator-web
```

## Usage

```typescript
import { bootstrapFrontendHost } from '@brix-sdk/runtime-orchestrator-web';
import { composition } from './composition';
import { capabilityBindings } from './capabilities';

const { runtimeContext, routeSnapshot } = await bootstrapFrontendHost({ composition, capabilityBindings });

// Render the host with routeSnapshot.routes and routeSnapshot.menus.
```

A composition that is incomplete, or that requires a capability nobody binds, does not start: `bootstrapFrontendHost`
throws a `FrontendHostCompositionError` or a `FrontendHostCapabilityResolutionError` whose `diagnostics` name each
place.

## License

Apache-2.0
