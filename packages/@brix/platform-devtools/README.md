# Platform DevTools

Platform DevTools contains development-time tooling for Brix. These packages support scaffolding, architectural governance, and design-system support, but they are not runtime dependencies of production Hosts or plugins.

## Tooling Scope

| Package | Purpose | Typical Usage |
|---------|---------|---------------|
| `@brix-sdk/create-brix` | scaffolding CLI for governed plugin, operational and UI modules | `create-brix phase7 <kind> <name>` |
| `@brix-sdk/platform-design-tokens` | shared design tokens for frontend development | `devDependencies` |
| `architecture-guard` | architecture conformance checks for Java modules | build and CI validation |
| `eslint-config-architecture` | architecture-aware ESLint rules for frontend code | frontend linting |

## Quick Start

### Create a Plugin

```bash
pnpm add -g @brix-sdk/create-brix
create-brix phase7 plugin orders
```

## Repository Layout

```text
platform-devtools/
├── @brix-sdk/
�?  ├── create-brix/
�?  └── design-tokens/
├── architecture-guard/
└── eslint-config-architecture/
```

## Usage Rules

| Rule | Description |
|------|-------------|
| Runtime modules must not depend on devtools at runtime | DevTools remain build-time and authoring-time only |
| Generated code must follow the Runtime Shell architecture | Scaffolding must preserve layer boundaries and contract-first design |
| Architecture rules must reflect the blueprint | Governance logic must stay aligned with the Runtime Shell design |

## Development

From the repository's root, for one package at a time:

```bash
pnpm install
pnpm --filter @brix-sdk/create-brix run build
pnpm --filter @brix-sdk/eslint-config-architecture run test
```

## License

Apache License 2.0. See [LICENSE](LICENSE) for details.
