---
id: testing
title: Testing Guide
sidebar_label: Testing
sidebar_position: 4
---

# Testing Guide

This guide covers testing strategies for Brix plugins, including unit tests, integration tests, and architecture tests.

## Testing Philosophy

Brix's capability-based architecture enables **fast, isolated unit tests** without spinning up real infrastructure:

| Traditional | Brix |
|-------------|------|
| Integration tests with real DB | Unit tests with a mocked PersistenceCapability and its repositories |
| TestContainers for Kafka | Mocked EventBusCapability |
| Embedded Redis | Mocked CacheCapability |
| Slow, flaky tests | Fast, reliable tests |

## Test Dependencies

### Java (Backend)

```xml
<dependency>
    <groupId>io.brix</groupId>
    <artifactId>testing-utils</artifactId>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>io.brix</groupId>
    <artifactId>architecture-guard</artifactId>
    <version>3.2.0</version>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>com.tngtech.archunit</groupId>
    <artifactId>archunit-junit6</artifactId>
    <version>1.5.1</version>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.junit.jupiter</groupId>
    <artifactId>junit-jupiter</artifactId>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.mockito</groupId>
    <artifactId>mockito-core</artifactId>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.assertj</groupId>
    <artifactId>assertj-core</artifactId>
    <scope>test</scope>
</dependency>
```

### TypeScript (Frontend)

```json
{
  "devDependencies": {
    "@brix/testing-utils-web": "workspace:*",
    "@testing-library/react": "^14.0.0",
    "@testing-library/jest-dom": "^6.0.0",
    "vitest": "^1.0.0"
  }
}
```

## Unit Testing

### Backend Services

Use `@BrixTest` annotation for automatic capability mocking:

```java
// OrderServiceTest.java
package com.example.order.service;

import io.brix.testing.BrixTest;
import io.brix.testing.MockCapability;
import io.brix.runtime.sdk.api.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;

import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@BrixTest
class OrderServiceTest {
    
    @MockCapability
    private DataAccessCapability dataAccess;
    
    @MockCapability
    private EventBusCapability eventBus;
    
    @MockCapability
    private CacheCapability cache;
    
    private OrderService orderService;
    
    @BeforeEach
    void setUp() {
        orderService = new OrderServiceImpl(dataAccess, eventBus, cache);
    }
    
    @Test
    void shouldCreateOrderAndPublishEvent() {
        // Arrange
        var command = new CreateOrderCommand("customer-1", List.of(
            new OrderItem("product-1", "Widget", 2, 9.99)
        ));
        
        when(dataAccess.save(any(Order.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        
        // Act
        Order result = orderService.createOrder(command);
        
        // Assert
        assertThat(result.getId()).isNotNull();
        assertThat(result.getCustomerId()).isEqualTo("customer-1");
        assertThat(result.getStatus()).isEqualTo(OrderStatus.PENDING);
        
        // Verify event was published
        var eventCaptor = ArgumentCaptor.forClass(OrderCreatedEvent.class);
        verify(eventBus).publish(eventCaptor.capture());
        
        var event = eventCaptor.getValue();
        assertThat(event.orderId()).isEqualTo(result.getId());
    }
    
    @Test
    void shouldReturnCachedOrder() {
        // Arrange
        var cachedOrder = Order.builder()
            .id("order-123")
            .customerId("customer-1")
            .build();
        
        when(cache.get("order:order-123", Order.class))
            .thenReturn(Optional.of(cachedOrder));
        
        // Act
        var result = orderService.findById("order-123");
        
        // Assert
        assertThat(result).hasValue(cachedOrder);
        verify(dataAccess, never()).findById(any(), any());  // Cache hit
    }
    
    @Test
    void shouldFallbackToDatabaseOnCacheMiss() {
        // Arrange
        when(cache.get(anyString(), any())).thenReturn(Optional.empty());
        
        var order = Order.builder()
            .id("order-123")
            .customerId("customer-1")
            .build();
        
        when(dataAccess.findById(Order.class, "order-123"))
            .thenReturn(order);
        
        // Act
        var result = orderService.findById("order-123");
        
        // Assert
        assertThat(result).hasValue(order);
        verify(cache).set(eq("order:order-123"), eq(order), any());  // Cached
    }
}
```

### Event Handlers

Test event handlers with mocked dependencies:

```java
@BrixTest
class PaymentEventHandlerTest {
    
    @Mock
    private OrderService orderService;
    
    private PaymentEventHandler handler;
    
    @BeforeEach
    void setUp() {
        handler = new PaymentEventHandler(orderService);
    }
    
    @Test
    void shouldCompleteOrderOnPaymentSuccess() {
        // Arrange
        var event = new PaymentCompletedEvent(
            "event-1",
            "order-123",
            "payment-456",
            "99.99"
        );
        
        // Act
        handler.onPaymentCompleted(event);
        
        // Assert
        verify(orderService).completeOrder("order-123");
    }
    
    @Test
    void shouldBeIdempotent() {
        // Arrange
        var event = new PaymentCompletedEvent(
            "event-1",  // Same event ID
            "order-123",
            "payment-456",
            "99.99"
        );
        
        // Act - process twice
        handler.onPaymentCompleted(event);
        handler.onPaymentCompleted(event);
        
        // Assert - only processed once
        verify(orderService, times(1)).completeOrder("order-123");
    }
}
```

### Frontend ViewModels

Use `renderHook` with mocked capabilities:

```typescript
// useOrders.test.ts
import { renderHook, act, waitFor } from '@testing-library/react';
import { mockCapability, CapabilityProvider } from '@brix/testing-utils-web';
import { HttpCapability } from '@brix/runtime-sdk-api-web';
import { useOrders } from '../useOrders';

describe('useOrders', () => {
  let mockHttp: jest.Mocked<HttpCapability>;
  
  beforeEach(() => {
    mockHttp = mockCapability(HttpCapability);
  });
  
  function wrapper({ children }: { children: React.ReactNode }) {
    return (
      <CapabilityProvider capabilities={{ [HttpCapability]: mockHttp }}>
        {children}
      </CapabilityProvider>
    );
  }
  
  it('should load orders on mount', async () => {
    const orders = [
      { id: '1', customerName: 'Alice', total: 100 },
      { id: '2', customerName: 'Bob', total: 200 },
    ];
    mockHttp.get.mockResolvedValue(orders);
    
    const { result } = renderHook(() => useOrders(), { wrapper });
    
    // Initially loading
    expect(result.current.isLoading).toBe(true);
    
    // Wait for load
    await waitFor(() => {
      expect(result.current.isLoading).toBe(false);
    });
    
    expect(result.current.orders).toEqual(orders);
    expect(mockHttp.get).toHaveBeenCalledWith('/api/orders');
  });
  
  it('should handle errors', async () => {
    mockHttp.get.mockRejectedValue(new Error('Network error'));
    
    const { result } = renderHook(() => useOrders(), { wrapper });
    
    await waitFor(() => {
      expect(result.current.isLoading).toBe(false);
    });
    
    expect(result.current.error?.message).toBe('Network error');
    expect(result.current.orders).toEqual([]);
  });
  
  it('should delete order optimistically', async () => {
    const orders = [
      { id: '1', customerName: 'Alice', total: 100 },
      { id: '2', customerName: 'Bob', total: 200 },
    ];
    mockHttp.get.mockResolvedValue(orders);
    mockHttp.delete.mockResolvedValue(undefined);
    
    const { result } = renderHook(() => useOrders(), { wrapper });
    
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    
    await act(async () => {
      await result.current.deleteOrder('1');
    });
    
    expect(result.current.orders).toHaveLength(1);
    expect(result.current.orders[0].id).toBe('2');
    expect(mockHttp.delete).toHaveBeenCalledWith('/api/orders/1');
  });
});
```

### Frontend Components

Test components with Testing Library:

```tsx
// OrderTable.test.tsx
import { React } from '@brix/shared-runtime-web';
import { render, screen, fireEvent } from '@testing-library/react';
import { OrderTable } from '../OrderTable';

describe('OrderTable', () => {
  const orders = [
    { id: '1', customerName: 'Alice', total: 100 },
    { id: '2', customerName: 'Bob', total: 200 },
  ];
  
  it('should render all orders', () => {
    render(<OrderTable orders={orders} onDelete={() => {}} />);
    
    expect(screen.getByText('Alice')).toBeInTheDocument();
    expect(screen.getByText('Bob')).toBeInTheDocument();
    expect(screen.getByText('$100.00')).toBeInTheDocument();
    expect(screen.getByText('$200.00')).toBeInTheDocument();
  });
  
  it('should call onDelete with correct id', () => {
    const onDelete = jest.fn();
    render(<OrderTable orders={orders} onDelete={onDelete} />);
    
    const deleteButtons = screen.getAllByRole('button', { name: /delete/i });
    fireEvent.click(deleteButtons[0]);
    
    expect(onDelete).toHaveBeenCalledWith('1');
  });
  
  it('should show empty state', () => {
    render(<OrderTable orders={[]} onDelete={() => {}} />);
    
    expect(screen.getByText(/no orders/i)).toBeInTheDocument();
  });
});
```

## Architecture Tests

The Architecture Guard (`io.brix:architecture-guard`) ships its rules as ArchUnit rule sets, and the `archunit-junit6`
engine above runs them with your other tests. Add one test class to each backend module, the api module too. Each runs
the profile of its module's `moduleKind` (root BRX-RS-MANIFEST-009): `pluginApiProfile()` for `plugin-api`,
`pluginProfile()` for `plugin-core` and `plugin-server`, `operationalProfile()` for `platform-operational`:

```java
// ArchitectureTest.java
package com.example.order;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.ArchTests;
import com.tngtech.archunit.lang.ArchRule;

import io.brix.architecture.guard.BrixArchitectureRules;
import io.brix.architecture.guard.ModuleClasses;

@AnalyzeClasses(locations = ModuleClasses.class)
class ArchitectureTest {

    /** The guard's rule set for plugin code. */
    @ArchTest
    static final ArchTests brixRules = BrixArchitectureRules.pluginProfile();

    /** A rule of your own: handlers call domain services, not repositories. */
    @ArchTest
    static final ArchRule handlersShouldNotAccessRepositories = noClasses()
        .that().resideInAPackage("..handler..")
        .should().dependOnClassesThat()
        .resideInAPackage("..repository..")
        .because("handlers call domain services, not repositories")
        .allowEmptyShould(true);
}
```

- `BrixArchitectureRules`, in `io.brix.architecture.guard`, is the entry point. The rule classes behind it, such as
  `AdapterIsolationRule`, are final and offer static rules only: use them, do not extend them.
- `allowEmptyShould(true)` lets a rule of your own pass in a module that has none of the classes it selects, such as
  a core module without handlers.
- `mvn test` runs every rule as a test. A class that breaks one fails the build, with the rule's reason.

### Standard Architecture Rules

`BrixArchitectureRules.pluginProfile()` refuses what the table lists. Every row but "Layers", "Other plugins" and the
platform tenant half of "Data ownership" checks every class your test imports, whatever its package, and fails when the
test imports none: a class is plugin code by the module it is in, not by the name of its package. So the test imports
the module's own packages. "Plugin manifest" looks at the module's files next to those classes.

| Area | Refused | In |
|---|---|---|
| Middleware clients | Kafka (`org.apache.kafka`, Spring Kafka), Redis (Spring Data Redis, Jedis, Lettuce, Redisson), Spring AMQP | All classes |
| HTTP clients | `RestTemplate`, `WebClient`, OpenFeign, OkHttp, `java.net.http`; Apache HttpClient, Feign, Retrofit, Netty, AsyncHttpClient, Jetty's client, Hutool HTTP, Spring's request factories and HTTP interfaces; the JDK's URL connections, opened URLs, sockets and channels | All classes |
| Infrastructure SDKs | Object stores and cloud vendors' SDKs (MinIO, AWS, Azure, Google Cloud, Alibaba Cloud, Tencent Cloud, Huawei Cloud, Qiniu); JDBC drivers and connection pools (root P-3) | All classes |
| Persistence | JDBC: `java.sql`, `javax.sql`, Spring JDBC. Other ways to data: Spring ORM and Spring DAO, their exception types included; the migration engines Flyway and Liquibase; jOOQ, MyBatis, MyBatis-Plus, Querydsl, EclipseLink, OpenJPA; R2DBC; the deprecated `DatabaseCapability`. Native SQL: `@Query(nativeQuery = true)`, `@NativeQuery`, `@Procedure`, named native queries, stored procedures and their result mappings, calling `createNativeQuery` and the like, a database function in JPQL (`FUNCTION(...)`, `sql(...)`). A schema or catalog in a mapping (`schema`, `catalog`, a table name with a dot). Spring's transaction API (`@Transactional`, `TransactionTemplate`, transaction managers and synchronizations, transactional event listeners) and JTA. Repositories, entities or components the container builds, registers or scans: `@EnableJpaRepositories` and the rest of Spring Data's repository configuration, Spring Data's repository factories and their infrastructure, `@EntityScan` with its scanner and scanned packages, `@Repository`, `@ComponentScan`. The persistence API outside DATA-024's whitelist: any Jakarta Persistence type it does not list (such as `@GeneratedValue`, `@Lob`, `@ElementCollection`, `EntityManager`, the exception types), all of `javax.persistence`, Hibernate beyond `@JdbcTypeCode(SqlTypes.JSON)`, Spring Data beyond the declarative repository types; `@JdbcTypeCode` with another type code; `@Modifying(clearAutomatically = true)` without `flushAutomatically = true`. DDL written into a mapping: `columnDefinition`, `options`, `comment` or `foreignKeyDefinition` on a whitelisted Jakarta Persistence annotation, nested ones included, an empty value too; the migrations hold column types, comments, check constraints and foreign key definitions, and a long text is `length = Integer.MAX_VALUE`. An annotation counts with the values a class sets on it, not with its members' defaults. A plugin declares its repository interfaces, takes them from `PersistenceCapability`, queries in JPQL and works in the unit of work the runtime opens, narrowed with `unitOfWork()`; the runtime registers the owner's entities from the manifest (root A-13, BRX-RS-DATA-024, DATA-025, DATA-026, DATA-027, DATA-028, DATA-037) | All classes; for the transaction API, the container's ways and the whitelist, except those a module lists (see below) |
| Spring container | `ApplicationContext`, `BeanFactory`, `@Value`, `ApplicationEventPublisher`, `@EventListener`, subclasses of `ApplicationEvent` | All classes |
| Reflection | The JDK's reflection API: `java.lang.reflect`, `java.lang.invoke`, `java.beans`, `Package`. Any member of `Class` beyond a type token's, which are its names, `isInstance`, `cast`, `isAssignableFrom`, the kind checks, arrays and enum constants, `getResource` and `getResourceAsStream`: so `forName`, `getMethod`, `getDeclaredField`, `getAnnotation`, `getClassLoader` and `getModule` are refused, and so is a member a later JDK adds until the guard lists it. Loading code: class loaders, a thread's context class loader, `ServiceLoader`, modules and module layers, `java.lang.instrument`, `load` and `loadLibrary` of `System` and `Runtime`, `java.lang.foreign`. The JDK's internals: `sun.misc`, `sun.reflect`, `jdk.internal`. The reflection, bytecode and class loading helpers of libraries: Spring's `ReflectionUtils`, `ClassUtils`, `MethodInvoker`, `BeanUtils`, bean wrappers and field accessors, `MethodIntrospector`, `SpringFactoriesLoader`, its CGLIB, Objenesis and ASM, Spring AOP, instrumentation and class reading; Byte Buddy, ASM, Objenesis, CGLIB, Javassist; Commons Lang's and Commons BeanUtils' reflection; Guava's `com.google.common.reflect`; Reflections, ClassGraph; Jackson's introspection, its `ClassUtil` and `TypeFactory` finding a class by its name; Kotlin reflection; AspectJ; the JAXB runtime's reflection; the reflection helpers of Swagger and Resilience4j; MapStruct's `Mappers`. A serializable lambda passes: javac's `SerializedLambda` only describes it. A plugin takes its capabilities from `PluginContext.require()` or `find()`, calls other plugins through their generated clients, wires itself in explicit code and reads its own resources with `Class.getResourceAsStream` (root A-2, BRX-RS-ERROR-005, MANIFEST-016, MANIFEST-019). The rule judges what a class names and is no sandbox: code called by a name held in data passes it, and code the platform does not trust runs in a process of its own (root AUTH-001, AUTH-002, S-11) | All classes |
| Threads | The JDK's threads: creating a `Thread` or a class assignable to it (a subclass's `super(...)` and `Thread::new` too); any member of `Thread` beyond reading, interrupting or waiting on a thread, which are the current thread, its name, id, state and priority, `interrupt`, `sleep`, `onSpinWait`, `yield` and `holdsLock`: so `start`, `setDaemon`, `setName`, `ofVirtual` and `startVirtualThread` are refused, and so is a member a later JDK adds until the guard lists it; `Thread.Builder`, `ThreadGroup`. Pools and handing work over: `Executor`, `Executors`, `ThreadFactory`, `ForkJoinTask`, `ForkJoinWorkerThread`, `CompletionService`, `RejectedExecutionHandler`, `SubmissionPublisher`, `StructuredTaskScope`, and every class assignable to one of them, a module's own included. Work on the JDK's common pool or its timer thread: a `CompletionStage`'s members whose names end in `Async`, with an executor or without, `delayedExecutor`, `defaultExecutor`, `orTimeout`, `completeOnTimeout`; `parallelStream`, a stream's `parallel`, `Arrays.parallelSort`, `parallelSetAll` and `parallelPrefix`, `ConcurrentHashMap`'s bulk operations with a parallelism threshold. The JDK's other types with threads of their own: `java.util.Timer`, `TimerTask`, `javax.swing.Timer`, `javax.management.timer`, `Cleaner`, `WatchService` and `FileSystem.newWatchService`, `AsynchronousFileChannel`, `AsynchronousChannelGroup`. Processes and shutdown hooks: `ProcessBuilder`, `Process`, `ProcessHandle`, `exec`, `addShutdownHook` and `removeShutdownHook` of `Runtime`. Spring's scheduling and tasks: `@Scheduled`, `@Async`, `@EnableScheduling`, `@EnableAsync`, `TaskScheduler`, `TaskExecutor` and the rest of `org.springframework.scheduling` and `org.springframework.core.task`, Spring Boot's task builders and properties, `FutureUtils`. The schedulers Quartz, ShedLock, JobRunr, db-scheduler, XXL-JOB, ElasticJob and PowerJob. Libraries with threads of their own: Reactor, RxJava, Kotlin's coroutines, Vert.x, Akka, Pekko, Guava's `util.concurrent`, Tomcat's thread pools, Hutool's threads and cron, and the thread factories, pools and schedulers of Commons Lang, Resilience4j and Micrometer; the list of libraries is closed, and one it does not name passes unless a type of it is assignable to one of the JDK's types above. The L2A's deprecated `SchedulingCapability` and `ScheduledTaskHandle`, and `getScheduling()` of `RuntimeContext`, `Host` and `AbstractModule`. Waiting passes (`Thread.sleep`, `TimeUnit`, `CountDownLatch`, a future's `get` and `join`), and so do locks, atomics, the sequential operations of concurrent collections, `ThreadLocal` and composing a `CompletionStage` without `Async`. A plugin declares a task under `tasks.provides` in its manifest and implements `ManagedTask`, and the runtime runs it by the manifest's trigger, deadline, concurrency and retries; a handler returns a `CompletionStage`, and work for later goes out through the Outbox as an event or a command (root A-24, MANIFEST-014, MANIFEST-026, MANIFEST-029, MANIFEST-030). The rule judges what a class names: a stream made parallel by an argument, as in `StreamSupport.stream(spliterator, true)`, passes it, and so does a JDK class that starts a thread inside without naming one in its signature | All classes |
| Configuration and output | `System.out`, `System.err`, `printStackTrace()`, `System.getenv()`, `System.getProperty()` | All classes |
| Exceptions | Throwing a generic `Throwable`, `Exception` or `RuntimeException` | All classes |
| Messaging | `KafkaTemplate`, `RabbitTemplate`, `KafkaProducer`, `StreamBridge`, `JmsTemplate`, broker SDKs and listeners (Kafka, RabbitMQ, JMS), the outbox and relay implementation | All classes |
| Runtime | The runtime's implementation, `io.runtime.orchestrator` | All classes |
| Plugin manifest | A manifest at another place than `META-INF/brix/plugin-manifest.yaml`: `META-INF/plugin-manifest.json`, `.yaml` or `.yml`, `META-INF/brix/plugin-manifest.json` or `.yml`. A `BrixPlugin` provider whose artifact has no `META-INF/brix/plugin-manifest.yaml` (root BRX-RS-MANIFEST-001) | The module's files |
| Spring MVC | `@RestController` and `@Controller`: the runtime's dispatcher publishes every plugin endpoint (root BRX-RS-MANIFEST-016, MANIFEST-021) | All classes, except those a module lists (see below) |
| Security | JWT and JOSE (JJWT, Nimbus, jose4j, Spring Security's JWT and resource-server support), Auth0, Spring Security crypto, the Spring OAuth2 client | All classes, except those a module lists (see below) |
| Layers | `..core..` depending on `..server..` or `..adapter..`; `..domain..` depending on `..service..`, `..server..`, `..adapter..`, `..repository..`, Spring Web or Spring Data; `LoggerFactory` in `..domain..` or `..entity..` | Those packages |
| Commands | The string command gateway, deprecated for removal in 4.0.0: `CommandRequest`, and calling or referencing `CommandCapability.submit(CommandRequest)`. Send a command with `client(...)` and the owner's generated `CommandType` (root A-22) | All classes |
| Contract types | Calling or referencing `CommandType.of`, `QueryType.of` or `QueryType.optional`. Take a query or command type from the owner's generated constants class, which the contract generator marks `@GeneratedContractConstants`; only such a class may call them (root A-22) | Classes without that mark |
| Other plugins | Another plugin's classes outside its `api` package | Plugin packages |
| Data ownership | Another data owner's repository | All classes |
| Data ownership | The platform tenant module's entities, repositories, mappers and validation | Plugin packages |

Capabilities live in `io.runtime.sdk.*`, the packages of `runtime-sdk-api`: use them instead. The guard has other
profiles for other modules: `pluginApiProfile()` for a plugin's api module ([below](#plugin-api-modules)),
`adapterProfile()`, `sdkProfile()`, `commonsProfile()` and `operationalProfile()`.

A module that already read configuration with `@Value` when it started running the profile lists those members, one
per line as `<class name>#<member name>` (a constructor is `<init>`), in `META-INF/brix/guard/spring-value-readers.txt`
of its test resources, under an approved exemption. The rule lets exactly those members through: another `@Value`
field, method or parameter fails, in the listed class too, and a class name alone lists nothing. The lists only shrink.

A module whose classes already used a JWT library or Spring Security crypto when the rule reached them lists those
classes, one per line, in `META-INF/brix/guard/jwt-library-users.txt` or `META-INF/brix/guard/spring-crypto-users.txt`
of its test resources, under an approved exemption. A listed class and its nested classes pass that rule only: a class
on the JWT list may not use Spring Security crypto. Any other class of the module fails. The lists only shrink.

A module whose classes already used Spring's transaction API or JTA when the persistence rules reached them lists
those classes in `META-INF/brix/guard/spring-transaction-users.txt` of its test resources, under an approved
exemption: the listed classes and their nested classes pass `noSpringTransactionApi` and nothing else, any other
class of the module fails, and the list only shrinks as the classes move to `PersistenceCapability`. Classes that
already let the container build repositories, register entities or scan components are listed the same way in
`META-INF/brix/guard/container-persistence-users.txt`, for `noContainerManagedPersistence` only, and classes that
already used the persistence API outside the whitelist in `META-INF/brix/guard/persistence-outside-whitelist-users.txt`,
for `noPersistenceApiOutsideWhitelist` only, DDL in their mappings included.

A module that already had Spring MVC controllers when the rule reached it lists those classes, one per line, in
`META-INF/brix/guard/spring-mvc-controllers.txt` of its test resources, under an approved exemption, and removes each
when its endpoints move to the runtime. Any other controller of the module fails. The list only shrinks.

The test reads its own module's classes instead of naming packages: `@AnalyzeClasses(locations =
ModuleClasses.class)` reads `target/classes` next to the test's `target/test-classes`. A plugin's artifacts may share
package names, as a server's `controller` package next to a core's `service` package, so a test that names packages
also checks the classes of another artifact on its class path, or misses a package added later; `ModuleClasses` does
neither. Every plugin and operational module of brix reads its classes this way. A module that has no classes yet,
such as a plugin's core module before its first class, has nothing to check: `ModuleClasses` aborts the test, and its
rules are reported as skipped, with the reason, until the module has classes. A module with Java sources in
`src/main/java` but no classes fails. A plugin generated by `create-brix phase7 plugin` has such a test in each of its
api, core and server modules; the api module's runs `pluginApiProfile()`.

Plugin packages are those under the guard's plugin roots: `io.brix.app.<plugin>`, where `create-brix phase7 plugin`
puts a plugin, `io.brix.enterprise.app.<plugin>` and `io.brix.samples.<plugin>`. A plugin may use another plugin's
`api` package, its published contract, and nothing else of it. A plugin in a package of its own, such as
`com.example.todo`, gets every other rule in the table, but the guard cannot tell it from other plugins: the
"Other plugins" and "Data ownership" rows do not apply to it.

### Plugin API Modules

A plugin's `moduleKind=plugin-api` module publishes its contract: the query, command and event schemas, the records
and constants the contract generator writes from them, and the event payloads. Other plugins compile against it, so
whatever it uses becomes theirs. It runs `BrixArchitectureRules.pluginApiProfile()`: every rule of the plugin profile,
and on top (root BRX-RS-MANIFEST-006):

| Rule | Refused | In |
|---|---|---|
| `onlyContractTypes` | Any type outside the JDK's `java` packages, the L2A contract (`io.runtime.sdk`) and the module's own classes: Spring and Spring Data (`Page`, `Pageable`), Jakarta APIs such as Bean Validation, Jackson, Swagger, Hibernate, Lombok's `@Generated` and any other library, annotation-only or class-retained; another plugin's classes; the JDK's `javax` packages. An annotation counts with the values a class sets on it, not with its members' defaults. The schema is the contract's only source: the dispatcher validates requests against it, and its generated records check their values when they are made | All classes, except those a module lists (see below) |
| `noRuntimeSide` | The runtime side of the L2A contract, which only a plugin's running code uses: the plugin SPI and its contexts (`io.runtime.sdk.plugin`: `BrixPlugin`, handlers and their factories, `PluginContext`, the invocations), an internal contract's provider binding (`io.runtime.sdk.internalcontract`), the capabilities, their handles and their registry (the interfaces of `io.runtime.sdk.capability` but `TenantTarget`, and `io.runtime.sdk.capability.registry`), the old runtime entry (`RuntimeContext`, `AbstractModule`, `@Module`, `@EventHandler`), the host's types and the invocation metrics. The contract's own L2A types stay allowed: queries, commands, events, pages, errors and the capability package's value types | All classes |

The module's own classes are the ones its test imports, so the test reads them with `ModuleClasses`: a type of the
same package in another artifact belongs to another module.

```java
@AnalyzeClasses(locations = ModuleClasses.class)
class ArchitectureTest {

    @ArchTest
    static final ArchTests apiRules = BrixArchitectureRules.pluginApiProfile();
}
```

The platform's api modules (platform-audit-api, platform-auth-api, platform-tenant-api), the samples' and the api
module `create-brix phase7 plugin` generates run it; the platform's run `commonsProfile()` next to it.

A module whose api classes already used more when the rule reached them lists those classes, one per line, in
`META-INF/brix/guard/api-non-contract-users.txt` of its test resources, under an approved exemption: the listed classes
and their nested classes pass `onlyContractTypes` and nothing else, any other class of the module fails, and the list
only shrinks. ArchUnit does not see an annotation written only on a type argument, such as `List<@NotBlank String>`:
keep such libraries out of an api module's dependencies. In the brix repository a test fails when an api module
declares any dependency but `io.brix:runtime-sdk-api` outside test scope
([Every Module Runs Its Profile](#every-module-runs-its-profile)).

### Platform Operational Modules

A `moduleKind=platform-operational` module, such as platform-admin, runs `BrixArchitectureRules.operationalProfile()`
(root A-26, BRX-RS-LAYER-015, LAYER-016). It refuses, in every class of the module:

| Area | Refused |
|---|---|
| Implementations | Plugins, `io.brix.enterprise` (Host and commercial code), infrastructure adapters |
| Spring | The container (`org.springframework.context`, `org.springframework.beans.factory`) and Spring MVC annotations |
| Runtime | `CapabilityRegistry`; the runtime's implementation `io.runtime.orchestrator`, except the operational SPI `io.runtime.orchestrator.operational` |
| Platform modules | Any `io.brix.platform` class outside the module, except a Data Owner's internal contracts and published api (`io.brix.platform.<module>.internal`, `io.brix.platform.<module>.api`): never an Owner's repository, entity, service or configuration, nor a platform library |

The module's own classes are the ones its test imports, so the test reads them with `ModuleClasses`, and a module
with sources but no classes fails:

```java
@AnalyzeClasses(locations = ModuleClasses.class)
class ArchitectureTest {

    @ArchTest
    static final ArchTests operationalRules = BrixArchitectureRules.operationalProfile();
}
```

platform-admin, platform-auth-operational and a module generated by `create-brix phase7 operational` have this test.

### Every Module Runs Its Profile

In the brix repository, the guard module's `RepositoryGuardProfilesTest` fails the build when a plugin or operational
module does not run the profile of its `moduleKind`. It walks the repository's Maven modules and takes each module's
kind from metadata, never from its name (root BRX-RS-MANIFEST-009):

- a plugin's `META-INF/brix/plugin-manifest.yaml`, in `src/main/resources`, lists each of its modules with its
  `moduleKind` in `modules[]`, and each entry names a module of the repository by its `groupId` and `artifactId`;
- an operational module's `META-INF/brix/platform-operational.yaml` says `moduleKind: platform-operational`;
- a module has one kind, and a module with main classes under a plugin root (`io.brix.app`, `io.brix.enterprise.app`,
  `io.brix.samples`) is listed by a manifest as `plugin-api`, `plugin-core` or `plugin-server`. The kinds
  `shared-contract`, `ui-web` and `ui-mobile` have no guard profile.

Each such module has a test under `src/test/java` that imports with exactly `@AnalyzeClasses(locations =
ModuleClasses.class)`, has no `@Disabled` or `@ArchIgnore` anywhere, and calls a profile of its kind:

| `moduleKind` | Profile |
|---|---|
| `plugin-api` | `pluginApiProfile()` |
| `plugin-core` | `pluginProfile()`, or the deprecated `coreProfileV2()` |
| `plugin-server` | `pluginProfile()` |
| `platform-operational` | `operationalProfile()` |

No test of the module calls the profile of another kind; `commonsProfile()` may come on top, as the platform's plugin
modules do. The check reads the sources without their comments and strings, and skips test resources, build output,
`node_modules`, hidden directories and templates, which have no `pom.xml`. The tests it finds run as usual.

The same test checks what the rules, which read bytecode, cannot see:

- An api module's pom and its parent poms declare no dependency but `io.brix:runtime-sdk-api` outside test scope,
  their profiles included (root BRX-RS-MANIFEST-006): whatever an api declares reaches every plugin that compiles
  against it. An api module whose parent pom is not in the repository fails, since the test cannot see what it
  inherits.
- An api or core module ships no ServiceLoader registration (`META-INF/services`) and no Spring auto-configuration or
  factories (`META-INF/spring.factories`, `META-INF/spring/`) in `src/main/resources`: a plugin's server module
  publishes its one provider (MANIFEST-011).

## Integration Tests

For complex scenarios, use `@BrixIntegrationTest`:

```java
@BrixIntegrationTest
@TestProfile("integration")
class OrderIntegrationTest {
    
    @Autowired
    private OrderService orderService;
    
    @Test
    void shouldCreateOrder() {
        var command = new CreateOrderCommand("customer-1", List.of(
            new OrderItem("product-1", "Widget", 1, 49.99)
        ));
        
        Order order = orderService.createOrder(command);
        
        assertThat(orderService.findById(order.getId())).isPresent();
    }
}
```

There is no in-memory event bus to read published events from or to publish into (standard-link plan D249, D250): a
plugin's events leave through its Owner bus, and every host carries them over Kafka. A test that follows an event end
to end starts the plugins in a host made of configuration with an embedded Kafka broker, as `sample-e2e` does, and
waits for the outbox row, the subscriber's change and the inbox receipt; see
[Events and Commands](./events-and-commands.md#testing).

## Test Configuration

### Vitest Config (Frontend)

```typescript
// vitest.config.ts
import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    globals: true,
    coverage: {
      provider: 'v8',
      reporter: ['text', 'html', 'lcov'],
      exclude: ['**/*.test.{ts,tsx}', '**/test/**'],
    },
  },
});
```

### Test Setup (Frontend)

```typescript
// src/test/setup.ts
import '@testing-library/jest-dom';
import { cleanup } from '@testing-library/react';
import { afterEach, vi } from 'vitest';

// Cleanup after each test
afterEach(() => {
  cleanup();
});

// Mock shared-runtime
vi.mock('@brix/shared-runtime-web', async () => {
  const React = await import('react');
  return {
    React,
    ...React,
  };
});
```

## Test Utilities

### Capability Mocking

```java
// Java
@MockCapability
private CacheCapability cache;

// TypeScript
const mockCache = mockCapability(CacheCapability);
mockCache.get.mockResolvedValue({ key: 'value' });
```

### Event Testing

```java
// Capture published events
ArgumentCaptor<DomainEvent> captor = ArgumentCaptor.forClass(DomainEvent.class);
verify(eventBus, times(2)).publish(captor.capture());

List<DomainEvent> events = captor.getAllValues();
assertThat(events).hasSize(2);
```

### Async Testing

```java
// Java - Awaitility
await()
    .atMost(Duration.ofSeconds(10))
    .pollInterval(Duration.ofMillis(100))
    .untilAsserted(() -> {
        var order = orderService.findById(orderId).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
    });
```

```typescript
// TypeScript - waitFor
await waitFor(() => {
  expect(result.current.isLoading).toBe(false);
}, { timeout: 5000 });
```

## Coverage Requirements

Recommended coverage thresholds:

| Type | Min Coverage |
|------|--------------|
| Services | 80% |
| ViewModels | 80% |
| Event Handlers | 90% |
| Controllers | 70% |
| Views | 60% |
| Overall | 75% |

Configure in Maven:

```xml
<plugin>
    <groupId>org.jacoco</groupId>
    <artifactId>jacoco-maven-plugin</artifactId>
    <executions>
        <execution>
            <id>check</id>
            <goals>
                <goal>check</goal>
            </goals>
            <configuration>
                <rules>
                    <rule>
                        <element>BUNDLE</element>
                        <limits>
                            <limit>
                                <counter>LINE</counter>
                                <value>COVEREDRATIO</value>
                                <minimum>0.75</minimum>
                            </limit>
                        </limits>
                    </rule>
                </rules>
            </configuration>
        </execution>
    </executions>
</plugin>
```

## CI Integration

```yaml
# .github/workflows/test.yml
name: Tests

on: [push, pull_request]

jobs:
  backend-tests:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          java-version: '17'
          distribution: 'temurin'
      
      - name: Run tests
        run: mvn test
      
      - name: Upload coverage
        uses: codecov/codecov-action@v4
        with:
          files: '**/target/site/jacoco/jacoco.xml'
  
  frontend-tests:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: pnpm/action-setup@v2
      - uses: actions/setup-node@v4
        with:
          node-version: '20'
          cache: 'pnpm'
      
      - run: pnpm install
      - run: pnpm test -- --coverage
      
      - name: Upload coverage
        uses: codecov/codecov-action@v4
        with:
          files: 'coverage/lcov.info'
```

## Next Steps

- [Plugin Development](./plugin-development) - End-to-end guide
- [Architecture Guard](./architecture-guard) - Enforcement rules
- [Deployment Guide](./deployment) - Production deployment
