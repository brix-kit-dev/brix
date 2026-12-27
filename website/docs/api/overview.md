---
id: overview
title: API Reference Overview
sidebar_label: Overview
sidebar_position: 1
---

# API Reference Overview

A plugin uses the platform through its SDK and through nothing else. This page says what the SDK holds and which page
explains each part. The signatures and their exact rules are in the sources: every public type carries its Javadoc or
TSDoc.

## Java: `io.brix:runtime-sdk-api`

The one artifact of the platform a plugin's server modules compile against.

### Packages

| Package | Holds |
|---|---|
| `io.runtime.sdk.plugin` | `BrixPlugin`, the plugin's entry point, its `PluginBootstrapContext` and `PluginContext`; the handlers of endpoints, queries, commands, events and tasks, with the invocation each one gets |
| `io.runtime.sdk.capability` | The capabilities listed below, and their requests, answers and errors |
| `io.runtime.sdk.event` | `IntegrationEvent`, its scope and reliability |
| `io.runtime.sdk.query`, `io.runtime.sdk.command` | The types and clients of typed queries and commands. The contract generator makes the owner's `QueryType` and `CommandType` constants from its schemas |
| `io.runtime.sdk.page` | `Page` and `PageRequest`, for lists |
| `io.runtime.sdk.error` | `BrixException`, `ErrorCode` and `ErrorCategory`, for a plugin's own errors |
| `io.runtime.sdk.internalcontract` | Contracts between the platform's own modules; a business plugin uses none |

### Capabilities

A plugin's manifest names each capability it uses, and its handler factories take it from the `PluginContext`; see
[How a Plugin Gets a Capability](../concepts/capability-contract.md#how-a-plugin-gets-a-capability).

| Capability | For | Guide |
|---|---|---|
| `PersistenceCapability` | The plugin's own repositories and its unit of work, inside the caller's tenant | [Persistence](../guides/backend-development.md#persistence) |
| `EventBusCapability` | Publishing the integration events the plugin declares | [Events and Commands](../guides/events-and-commands.md) |
| `CommandCapability` | Asking the plugin that owns some data to change it | [Commands](../guides/events-and-commands.md#commands) |
| `QueryCapability` | Reading another plugin's data | [Queries](../guides/queries.md) |
| `ExternalHttpCapability` | Calling the external services the plugin declares, and no other address | [External Services](../guides/external-services.md) |
| `AuthCapability` | The caller of the current request | [Endpoints](../guides/endpoints.md) |
| `StateStoreCapability` | Values under a key of your plugin and the call's tenant, with a time to live, shared by every instance of the host | [StateStoreCapability](../concepts/capability-contract.md#statestorecapability) |
| `LockCapability` | One holder of a key of your plugin and the call's tenant at a time, across the instances of the host | |
| `FileStorageCapability` | The files of the call's tenant: upload, download, and signed links for a browser | |
| `IdGeneratorCapability` | Ids that are unique across the instances of the host | |
| `NotificationCapability` | Emails made from the platform's templates | [Notifications](../guides/backend-development.md#notifications) |
| `ObservabilityCapability` | Log lines, measurements and attributes of the current span | [ObservabilityCapability](../concepts/capability-contract.md#observabilitycapability) |

The other capabilities in the package serve the platform's own modules: sign-in, tokens, passwords, one-time codes and
the tenants' memberships. A business plugin uses none of them.

There is no capability for a message queue or a cache of its own: work for later is an
[event or a command](../guides/events-and-commands.md), and work at set times is a [task](../guides/tasks.md) the
manifest declares.

## TypeScript

| Package | Holds |
|---|---|
| `@brix-sdk/runtime-sdk-api-web` | The contracts a plugin's pages use, such as `HttpCapability`, `EventBusCapability`, `AuthCapability` and `NavigationCapability`; no implementation and no framework |
| `@brix-sdk/runtime-sdk-react` | Their React hooks: `useHttp`, `useEventBus`, `useAuth`, `useNavigation`, `useTenant`, `useTheme` and others |
| `@brix-sdk/shared-runtime-web` | The one React instance the host and every plugin share |

[TypeScript pages](./typescript/runtime-sdk-api.md) · [Frontend Development](../guides/frontend-development.md)
