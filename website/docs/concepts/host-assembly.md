---
id: host-assembly
title: Host Assembly
sidebar_label: Host Assembly
sidebar_position: 5
---

# Host Assembly

The **host** (layer 3) makes one application of the runtime, the adapters, the platform's modules and the plugins. It
holds dependencies, settings and a main class, and no business logic.

## Design Constraint #6: Ultra-Thin Host

:::warning Ultra-Thin Host Principle
> A host is its `pom.xml`, its YAML settings, a main class and one bean, as below.
>
> **Forbidden in a host:** service classes, helper classes, any other bean, conditions, loops, transformed data.
:::

## What Is in a Host

```
my-host/
├── pom.xml                                          # which modules
└── src/main/
    ├── java/com/example/host/HostApplication.java   # the main class
    └── resources/application.yml                    # the settings
```

### pom.xml

The dependencies decide what the host has. Nothing is named twice: each module brings its own Spring Boot
auto-configuration, and the runtime finds a plugin by the services file in its server artifact.

| Module | Gives the host |
|---|---|
| `io.brix:runtime-orchestrator` | The runtime, which every host needs |
| `io.brix:infra-adapter-database` | The migrations every manifest names, run before anything else starts |
| `io.brix:infra-adapter-persistence-jpa` | `PersistenceCapability`, and each plugin's outbox and inbox |
| `io.brix:infra-adapter-outbox`, `io.brix:infra-adapter-kafka-core` | The way of events and commands: from the outboxes, over Kafka |
| `io.brix:infra-adapter-idgen` | `IdGeneratorCapability` |
| `io.brix:infra-adapter-redis` | `StateStoreCapability`, `LockCapability` |
| `io.brix:infra-adapter-minio`, `io.brix:infra-adapter-email-smtp`, `io.brix:infra-adapter-otel` | Files, mail, traces and metrics |
| `io.brix:infra-adapter-identity-provider` and the platform's modules for identities, tenants and sign-in | Who the caller is |
| `com.example:orders-server` | A plugin: its server artifact brings its core and api |

Add Spring Boot's `spring-boot-starter-webmvc`, `spring-boot-starter-data-jpa` and `spring-boot-starter-actuator`,
`flyway-core` with `flyway-database-postgresql`, and the PostgreSQL driver. The `pom.xml` of `sample-e2e` in the
repository lists the smallest set that runs two plugins which exchange events and commands.

### The main class

```java
package com.example.host;

@SpringBootApplication
public class HostApplication {

    public static void main(String[] args) {
        RuntimeShellBootstrap.start(SpringApplication.run(HostApplication.class, args));
    }

    /** Ends the process when the runtime cannot go on. */
    @Bean
    RuntimeShellFatalAction endOfTheProcess(RuntimeShellBootstrapProperties properties) {
        return reason -> System.exit(properties.getFatalExitCode());
    }
}
```

`SpringApplication.run` starts the adapters and runs the migrations. `RuntimeShellBootstrap.start` then starts the
plugins: it checks every manifest, lets each plugin bind its handlers, starts one after the other, and opens all
endpoints, queries, commands, subscriptions and tasks at once. Without that call the host runs no plugin
and is never ready. When the start fails, it logs the reason, closes the context and calls the `RuntimeShellFatalAction`
(see [A Host That Does Not Start](../guides/deployment.md#a-host-that-does-not-start)).

Keep the class in a package of its own, as here. Spring Boot looks for components and Spring Data repositories in the
packages below it, and a host does not start while its container holds a plugin's controller, `@Scheduled` method or
repository.

A host has no JPA entities of its own. Its persistence unit maps those of the plugins and platform modules whose
manifests declare `PersistenceCapability`; no package is scanned for entities, and an `@EntityScan` adds none.

### application.yml

```yaml
spring:
  application:
    name: my-host
  datasource:
    url: jdbc:postgresql://${DB_HOST:localhost}:5432/${DB_NAME:my_host}
    username: ${DB_USERNAME}
    password: ${DB_PASSWORD}
  jpa:
    open-in-view: false        # a host with the persistence adapter does not start at Spring Boot's default
  data:
    redis:
      host: ${REDIS_HOST:localhost}

brix:
  capability:
    required:                  # the host does not start without an adapter for each of these
      - io.runtime.sdk.capability.IdGeneratorCapability
      - io.runtime.sdk.capability.StateStoreCapability
  runtime-shell:
    host-mode: STANDALONE      # a process of its own, which ends when the runtime cannot go on
    required-plugins:          # the host does not start without these
      - orders
  query:
    max-deadline: 10s          # no query takes longer; a plugin that provides or asks queries needs it
  outbox:
    relay:
      enabled: true            # sends events and commands; without it no plugin that declares any runs
      owner: my-host
      persistence:
        enabled: true
  infra:
    kafka:
      bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:9092}
```

A setting that nothing reads does nothing, and nothing says so: take the names from these pages or from the class that
binds them, such as `KafkaEventBusProperties`. The [Deployment Guide](../guides/deployment.md) has what production adds.

A plugin on the class path that is not named under `required-plugins` runs too. When it cannot start, the host goes on
[without it](../guides/deployment.md#a-plugin-the-host-leaves-out).

## Another Adapter

A plugin names a capability, never the adapter behind it. So another adapter for the same capability is another
dependency and its settings in the host, and no plugin changes. Events and commands go over Kafka on every host, and a
plugin's data is kept in PostgreSQL.

## Host Anti-Patterns

❌ **Service class in Host**

```java
// VIOLATION: Business logic in Host
@Service
public class OrderProcessingService {
    public void processOrder(Order order) { ... }
}
```

❌ **Helper class in Host**

```java
// VIOLATION: Utility code in Host
public class StringUtils {
    public static String format(...) { ... }
}
```

❌ **Custom Bean definition**

```java
// VIOLATION: A module brings its beans with its own auto-configuration, and a plugin has none
@Configuration
public class CustomConfig {
    @Bean
    public MyCustomBean customBean() { ... }
}
```

❌ **Conditional logic**

```java
// VIOLATION: Logic belongs in plugins/adapters
@Component
public class ConditionalRouter {
    public void route(Message msg) {
        if (msg.getType().equals("A")) { ... }
    }
}
```

## Host Testing

A test starts the host as `main` does, on a throwaway PostgreSQL and an embedded Kafka broker:

```java
@SpringBootTest
class HostTest {

    @Autowired
    private RuntimeShellBootstrap runtime;

    @Test
    void everyRequiredPluginStarts() throws Exception {
        runtime.start().readyFuture().toCompletableFuture().get(60, TimeUnit.SECONDS);
    }
}
```

`sample-e2e` does this and then follows an order from one plugin to the other; see
[End to end](../guides/backend-development.md#end-to-end).

## Next Steps

- [Architecture Layers](./architecture-layers) - Complete layer breakdown
- [Deployment Guide](../guides/deployment) - Deploy hosts to production
- [Architecture Guard](../guides/architecture-guard) - Validate host compliance
