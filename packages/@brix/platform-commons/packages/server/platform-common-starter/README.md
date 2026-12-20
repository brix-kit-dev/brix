# Platform Common Starter

A Spring Boot starter for a Brix **host**. It configures what every host needs around the runtime. Plugins do not
depend on it: they work against the Runtime SDK only.

## What It Adds

| Auto-configuration | What a host gets | Switch (default) |
|---|---|---|
| `WebControllerAutoConfiguration` | `GlobalExceptionHandler`, the one error answer (`ApiResponse`) of the host's Spring MVC controllers and the HTTP Dispatcher; a log line per call; the `@Auditable` and `@CircuitProtected` aspects | `brix.audit.enabled`, `brix.audit.enhanced.enabled`, `brix.resilience.enabled` (`true`); none for the error answers |
| `CorsAutoConfiguration` | A CORS filter; other origins get nothing unless `brix.cors.allowed-origins` or `allowed-origin-patterns` names them | `brix.cors.enabled` (`true`) |
| `JacksonAutoConfig` | The host's JSON mapper | |
| `WebMvcAutoConfiguration` | A filter for the tenant, user and trace headers, and interceptors for outbound calls | `brix.web.enabled` (`true`) |
| `FlywayAutoConfiguration` | A Flyway customization and a check for equal versions | `spring.flyway.enabled` (`true`) |
| `I18nAutoConfiguration` | A `MessageSource` over the bundles that `brix.i18n.base-names` and `additional-base-names` name | `brix.i18n.enabled` (`true`) |
| `OpenApiAutoConfiguration` | The OpenAPI document of the host's Spring MVC controllers | `brix.openapi.enabled` (`true`) |
| `PlatformCacheAutoConfiguration` | Spring's cache abstraction, over the host's `StateStoreCapability` when it has one | `brix.cache.enabled` (`true`) |
| `SlowQueryLoggingAutoConfiguration` | A log of slow SQL, in the `dev` profile only | `brix.datasource.slow-query.enabled` (`true`) |

`StarterBeansTest` lists every bean. The starter scans no package: a class added to it becomes a bean only where an
auto-configuration names it.

The host calls no other service because of this starter. Plugins and their endpoints are known only to the runtime,
which reads `META-INF/brix/plugin-manifest.yaml` and publishes the endpoints through its one HTTP Dispatcher.

## Adding It to a Host

```xml
<dependency>
    <groupId>io.brix.platform</groupId>
    <artifactId>platform-common-starter</artifactId>
    <version>${brix.version}</version>
</dependency>
```

## License

Apache License 2.0. See [LICENSE](../../../LICENSE).
