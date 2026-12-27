/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.architecture.guard.profiles;

import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import io.brix.architecture.guard.rules.ConfigViaCapabilityRule;
import io.brix.architecture.guard.rules.CrossModuleViaCapabilityRule;
import io.brix.architecture.guard.rules.EventsViaCapabilityRule;
import io.brix.architecture.guard.rules.GeneratedContractClientsRule;
import io.brix.architecture.guard.rules.LoggingViaCapabilityRule;
import io.brix.architecture.guard.rules.NoContainerAssemblyRule;
import io.brix.architecture.guard.rules.NoDirectHttpClientsRule;
import io.brix.architecture.guard.rules.NoDirectPluginDependencyRule;
import io.brix.architecture.guard.rules.NoInfraAdapterRule;
import io.brix.architecture.guard.rules.NoInfrastructureSdkRule;
import io.brix.architecture.guard.rules.NoMiddlewareClientsRule;
import io.brix.architecture.guard.rules.NoPlatformInternalsRule;
import io.brix.architecture.guard.rules.NoReflectionRule;
import io.brix.architecture.guard.rules.NoRoleNameAuthorizationRule;
import io.brix.architecture.guard.rules.NoSpringContainerApiRule;
import io.brix.architecture.guard.rules.NoUnboundedWaitRule;
import io.brix.architecture.guard.rules.NoUnmanagedThreadsRule;
import io.brix.architecture.guard.rules.OnlyRuntimeSdkApiRule;
import io.brix.architecture.guard.rules.PluginManifestResourceRule;
import io.brix.architecture.guard.rules.DataOwnershipRule;
import io.brix.architecture.guard.rules.NoCyclicDependencyRule;
import io.brix.architecture.guard.rules.OutboxConsistencyRule;
import io.brix.architecture.guard.rules.PersistenceBoundaryRule;
import io.brix.architecture.guard.rules.SecurityBoundaryRule;

/**
 * Plugin Layer Architecture Constraints
 *
 * <p>Enforces all 12 architecture red lines. Every plugin module
 * must pass these constraints to ensure business code only accesses
 * infrastructure through Capability interfaces.</p>
 *
 * <p>The rules check every class the module's test imports, whatever its package: a module is plugin code by its
 * artifact, not by the names of its packages (root BRX-RS-MANIFEST-009, A-14). Only the rules about a plugin's own
 * layers look at packages by name ({@code ..core..}, {@code ..domain..}, {@code ..entity..}), and the rules about other
 * plugins look at packages under the plugin roots. {@code PluginProfileTest} names them: any other rule that checks
 * nothing in a module without those packages fails it.</p>
 *
 * <h2>Red Lines Covered</h2>
 * <ul>
 *   <li>Red Line 1: Plugins must not directly depend on infrastructure</li>
 *   <li>Red Line 2: Plugins must not bypass Runtime Shell</li>
 *   <li>Red Line 5: Plugins must support independent start/stop</li>
 *   <li>Red Line 8: Data isolation (Data Ownership)</li>
 *   <li>Red Line 11: No circular dependencies</li>
 *   <li>Red Line 12: Security boundary cannot be bypassed</li>
 *   <li>Red Line 13: Cross-service event consistency (Transactional Outbox)</li>
 *   <li>Root A-13: Data access only through PersistenceCapability</li>
 *   <li>Root A-2: Capabilities only through PluginContext, no reflection</li>
 *   <li>Root A-24: Only the runtime's threads; tasks only from the manifest</li>
 *   <li>Root RESILIENCE-001: No wait without a time limit</li>
 * </ul>
 *
 * <h2>Usage</h2>
 * <pre>{@code
 * @AnalyzeClasses(locations = ModuleClasses.class)
 * class ArchitectureTest {
 *     @ArchTest
 *     static final ArchTests rules = BrixArchitectureRules.pluginProfile();
 * }
 * }</pre>
 *
 * @author Brix Architecture Team
 * @since 3.1.0
 */
public class PluginProfile {

    // ==================== Rule 1: No infra adapter dependency ====================

    @ArchTest
    static final ArchRule noInfraAdapterDependency = NoInfraAdapterRule.rule();

    // ==================== Rule 2: No middleware clients ====================

    @ArchTest
    static final ArchRule noSpringKafka = NoMiddlewareClientsRule.noSpringKafka();

    @ArchTest
    static final ArchRule noApacheKafka = NoMiddlewareClientsRule.noApacheKafka();

    @ArchTest
    static final ArchRule noSpringDataRedis = NoMiddlewareClientsRule.noSpringDataRedis();

    @ArchTest
    static final ArchRule noJedis = NoMiddlewareClientsRule.noJedis();

    @ArchTest
    static final ArchRule noLettuce = NoMiddlewareClientsRule.noLettuce();

    @ArchTest
    static final ArchRule noRedisson = NoMiddlewareClientsRule.noRedisson();

    @ArchTest
    static final ArchRule noSpringAmqp = NoMiddlewareClientsRule.noSpringAmqp();

    /** No object store client, no cloud vendor SDK (root P-3) */
    @ArchTest
    static final ArchRule noObjectStorageOrCloudSdk = NoInfrastructureSdkRule.noObjectStorageOrCloudSdk();

    /** No JDBC driver, no connection pool (root P-3, A-13) */
    @ArchTest
    static final ArchRule noJdbcDriverOrPool = NoInfrastructureSdkRule.noJdbcDriverOrPool();

    // ==================== Rule 3: No HTTP clients ====================

    @ArchTest
    static final ArchRule noRestTemplate = NoDirectHttpClientsRule.noRestTemplate();

    @ArchTest
    static final ArchRule noWebClient = NoDirectHttpClientsRule.noWebClient();

    @ArchTest
    static final ArchRule noOpenFeign = NoDirectHttpClientsRule.noOpenFeign();

    @ArchTest
    static final ArchRule noOkHttp = NoDirectHttpClientsRule.noOkHttp();

    @ArchTest
    static final ArchRule noJdkHttpClient = NoDirectHttpClientsRule.noJdkHttpClient();

    /** No other HTTP client, no JDK connection or socket (root P-3, A-24) */
    @ArchTest
    static final ArchRule noOtherHttpClients = NoDirectHttpClientsRule.noOtherHttpClients();

    // ==================== Rule 4: Cross-module via Capability ====================

    @ArchTest
    static final ArchRule crossModuleViaCapability = CrossModuleViaCapabilityRule.rule();

    /** No direct plugin-to-plugin dependencies */
    @ArchTest
    static final ArchRule noDirectPluginDependency = NoDirectPluginDependencyRule.rule();

    /**
     * No hand-made query or command types: {@code CommandType.of}, {@code QueryType.of} and {@code QueryType.optional}
     * only in the constants classes the contract generator writes, marked {@code @GeneratedContractConstants} (root
     * A-22)
     */
    @ArchTest
    static final ArchRule noHandMadeQueryOrCommandTypes = GeneratedContractClientsRule.noHandMadeQueryOrCommandTypes();

    // ==================== Rule 5: Put together by the runtime, not by a container ====================

    @ArchTest
    static final ArchRule noSpringContainerApi = NoSpringContainerApiRule.rule();

    /**
     * Nothing that only a container acts on: of Spring its plain libraries and Spring Data alone, no servlet or filter,
     * no JAX-RS, no injection, lifecycle callback, interceptor, aspect or Bean Validation (root MANIFEST-016,
     * MANIFEST-021)
     */
    @ArchTest
    static final ArchRule noContainerAssembly = NoContainerAssemblyRule.rule();

    /**
     * In every plugin but the platform's own: not even what Spring Boot still puts those together with, such as
     * {@code @AutoConfiguration}, {@code @Bean} and {@code ObjectProvider} (root MANIFEST-016)
     */
    @ArchTest
    static final ArchRule noSpringAssembly = NoContainerAssemblyRule.noSpringAssembly();

    /**
     * In every plugin but the platform's own: no registration with Spring Boot in the module's files, neither
     * auto-configurations nor {@code spring.factories} (root MANIFEST-016)
     */
    @ArchTest
    static final ArchRule noSpringRegistration = NoContainerAssemblyRule.noRegistration();

    /**
     * No class with {@code @Bean} methods or an annotation of Spring's, and none registered with Spring Boot, names the
     * state store, the locks or the file storage: it would get the host's, whose names carry no tenant; the PluginContext
     * gives a plugin those of the call's tenant (multi-tenant T-14)
     */
    @ArchTest
    static final ArchRule noSharedStoreFromTheContainer = NoContainerAssemblyRule.noSharedStoreFromTheContainer();

    /**
     * No {@code CapabilityRegistry}: it holds the host's own capabilities, past the plugin's manifest and the tenant of
     * the call (root A-2, MANIFEST-016)
     */
    @ArchTest
    static final ArchRule noCapabilityRegistry = NoContainerAssemblyRule.noCapabilityRegistry();

    // ==================== Rule 6: Config via Capability ====================

    /** No standard stream access (System.out/err/in) */
    @ArchTest
    static final ArchRule configViaCapability = ConfigViaCapabilityRule.rule();

    /** No direct System.getenv() / System.getProperty() */
    @ArchTest
    static final ArchRule noSystemEnvAccess = ConfigViaCapabilityRule.noSystemEnvAccess();

    /** No @Value annotation */
    @ArchTest
    static final ArchRule noSpringValue = ConfigViaCapabilityRule.noSpringValue();

    // ==================== Rule 7: Logging constraints ====================

    /** No generic exceptions */
    @ArchTest
    static final ArchRule loggingViaCapability = LoggingViaCapabilityRule.rule();

    /** Domain/Entity layers must not use LoggerFactory */
    @ArchTest
    static final ArchRule noLoggerInDomain = LoggingViaCapabilityRule.noLoggerInDomain();

    // ==================== Rule 8: Events via EventBusCapability ====================

    @ArchTest
    static final ArchRule eventsViaCapability = EventsViaCapabilityRule.rule();

    /** No @EventListener annotation */
    @ArchTest
    static final ArchRule noEventListenerAnnotation = EventsViaCapabilityRule.noEventListenerAnnotation();

    /** No extending ApplicationEvent */
    @ArchTest
    static final ArchRule noApplicationEventSubclass = EventsViaCapabilityRule.noApplicationEventSubclass();

    // ==================== Rule 9: Plugin modules only depend on runtime-sdk-api ====================

    /** No dependency on runtime-orchestrator, the Runtime implementation (L2B) */
    @ArchTest
    static final ArchRule noRuntimeOrchestrator = OnlyRuntimeSdkApiRule.noRuntimeOrchestrator();

    // ==================== Rule 10: Data Ownership (Red Line 8) ====================

    /** Plugins must not access other plugins' repositories */
    @ArchTest
    static final ArchRule noCrossPluginRepositoryAccess = DataOwnershipRule.noCrossPluginRepositoryAccess();

    /** Of the platform's modules only what they publish for plugins, their api packages (root §3.2, LAYER-004) */
    @ArchTest
    static final ArchRule noPlatformInternals = NoPlatformInternalsRule.rule();

    // ==================== Rule 11: No Cyclic Dependencies (Red Line 11) ====================

    /** Core layer must not depend on Server layer */
    @ArchTest
    static final ArchRule coreNotDependOnServer = NoCyclicDependencyRule.coreNotDependOnServer();

    /** Core layer must not depend on Adapter layer */
    @ArchTest
    static final ArchRule coreNotDependOnAdapter = NoCyclicDependencyRule.coreNotDependOnAdapter();

    /** Domain layer must be pure */
    @ArchTest
    static final ArchRule domainNotDependOnInfrastructure = NoCyclicDependencyRule.domainNotDependOnInfrastructure();

    // ==================== Rule 12: Security Boundary (Red Line 12) ====================

    /** Plugins must not use JWT libraries directly */
    @ArchTest
    static final ArchRule noDirectJwtUsage = SecurityBoundaryRule.noDirectJwtUsage();

    /** Plugins must not use Auth0 libraries directly */
    @ArchTest
    static final ArchRule noDirectAuth0Usage = SecurityBoundaryRule.noDirectAuth0Usage();

    /** Plugins must not use crypto libraries directly */
    @ArchTest
    static final ArchRule noDirectCryptoUsage = SecurityBoundaryRule.noDirectCryptoUsage();

    /** Plugins must not implement OAuth2 client directly */
    @ArchTest
    static final ArchRule noDirectOAuth2ClientUsage = SecurityBoundaryRule.noDirectOAuth2ClientUsage();

    /**
     * Plugins authorize on permission codes, never on role names: no {@code hasRole}/{@code hasAnyRole} call or method
     * reference, whatever declares the method (super-admin BRX-SA-AUTH-006, multi-tenant T-29)
     */
    @ArchTest
    static final ArchRule noRoleNameChecks = NoRoleNameAuthorizationRule.noRoleNameChecks();

    // ==================== Rule 13: Transactional Outbox (Red Line 13) ====================

    /** Plugins must not use KafkaTemplate directly */
    @ArchTest
    static final ArchRule noDirectKafkaTemplateUsage = OutboxConsistencyRule.noDirectKafkaTemplateUsage();

    /** Plugins must not use RabbitTemplate directly */
    @ArchTest
    static final ArchRule noDirectRabbitTemplateUsage = OutboxConsistencyRule.noDirectRabbitTemplateUsage();

    /** Plugins must not create KafkaProducer directly */
    @ArchTest
    static final ArchRule noDirectKafkaProducerUsage = OutboxConsistencyRule.noDirectKafkaProducerUsage();

    /** Plugins must not use StreamBridge directly */
    @ArchTest
    static final ArchRule noDirectStreamBridgeUsage = OutboxConsistencyRule.noDirectStreamBridgeUsage();

    /** Plugins must not use JmsTemplate directly */
    @ArchTest
    static final ArchRule noDirectJmsTemplateUsage = OutboxConsistencyRule.noDirectJmsTemplateUsage();

    /** Plugins must not depend on Outbox or Relay implementation packages */
    @ArchTest
    static final ArchRule noDirectOutboxImplementationDependency =
            OutboxConsistencyRule.noDirectOutboxImplementationDependency();

    /** Plugins must not depend on broker SDK packages */
    @ArchTest
    static final ArchRule noBrokerSdkDependencies = OutboxConsistencyRule.noBrokerSdkDependencies();

    // ==================== Rule 14: Data only through PersistenceCapability (root A-13) ====================

    /** No JDBC: no {@code java.sql}, {@code javax.sql} or Spring JDBC (root A-13, DATA-025) */
    @ArchTest
    static final ArchRule noJdbcApi = PersistenceBoundaryRule.noJdbcApi();

    /**
     * No other way to data: no Spring ORM or DAO support and their exception types, no migration engine, no other SQL
     * or ORM library, no R2DBC (root A-13, DATA-025, DATA-042)
     */
    @ArchTest
    static final ArchRule noOtherDataAccessApi = PersistenceBoundaryRule.noOtherDataAccessApi();

    /**
     * No native SQL: no native query, stored procedure or named native query, no call that runs native SQL, no database
     * function in JPQL (root A-13, DATA-025, DATA-030)
     */
    @ArchTest
    static final ArchRule noNativeSql = PersistenceBoundaryRule.noNativeSql();

    /** No schema or catalog in a mapping (root DATA-025, DATA-037) */
    @ArchTest
    static final ArchRule noHardcodedSchema = PersistenceBoundaryRule.noHardcodedSchema();

    /** No Spring transaction API, no JTA: the runtime opens the owner's unit of work (root A-13, DATA-025, DATA-028) */
    @ArchTest
    static final ArchRule noSpringTransactionApi = PersistenceBoundaryRule.noSpringTransactionApi();

    /**
     * No repository, entity or component the container builds, registers or scans: no {@code @EnableJpaRepositories}
     * or other Spring Data repository configuration or factory, no {@code @EntityScan}, {@code @Repository} or
     * {@code @ComponentScan} (root A-13, DATA-025, DATA-026, DATA-027)
     */
    @ArchTest
    static final ArchRule noContainerManagedPersistence = PersistenceBoundaryRule.noContainerManagedPersistence();

    /**
     * Only the persistence API DATA-024 whitelists: no other Jakarta Persistence type, no {@code javax.persistence}, no
     * Hibernate beyond {@code @JdbcTypeCode(SqlTypes.JSON)}, no Spring Data beyond the declarative repositories, no
     * {@code @Modifying} that clears without flushing, no DDL written into a mapping ({@code columnDefinition},
     * {@code options}, {@code comment}, {@code foreignKeyDefinition}) (root A-13, DATA-024, DATA-025)
     */
    @ArchTest
    static final ArchRule noPersistenceApiOutsideWhitelist = PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist();

    // ==================== Rule 15: No reflection (root A-2) ====================

    /**
     * No reflection: no {@code java.lang.reflect}, {@code java.lang.invoke}, {@code java.beans} or {@code Package}, no
     * member of {@code Class} beyond a type token's, no class loader, {@code ServiceLoader}, module, instrumentation or
     * native library, none of the JDK's internals and no library's reflection helpers; capabilities come from
     * {@code PluginContext} (root A-2, BRX-RS-ERROR-005, MANIFEST-016, MANIFEST-019)
     */
    @ArchTest
    static final ArchRule noReflection = NoReflectionRule.rule();

    // ==================== Rule 16: No unmanaged threads, no wait without an end (root A-24) ====================

    /**
     * No thread, pool, timer, scheduler, process or shutdown hook of the plugin's own: no {@code Thread} it creates or
     * changes, no {@code Executor}, {@code Executors}, {@code ForkJoinTask}, {@code Timer} or {@code ProcessBuilder},
     * nothing run on the JDK's common pool ({@code *Async}, parallel streams), no Spring scheduling or tasks, no
     * scheduler or library with threads of its own; a task comes from the manifest's {@code tasks.provides} as a
     * {@code ManagedTask} (root A-24, MANIFEST-014, MANIFEST-026, MANIFEST-029, MANIFEST-030)
     */
    @ArchTest
    static final ArchRule noUnmanagedThreads = NoUnmanagedThreadsRule.rule();

    /**
     * No wait without a time limit: no {@code join()}, no {@code get()}, {@code await()}, {@code acquire()},
     * {@code take()}, {@code put(element)}, {@code lock()} or {@code wait()} where the same type takes a limit. The
     * runtime cannot take back a thread that waits for ever (root BRX-RS-RESILIENCE-001)
     */
    @ArchTest
    static final ArchRule noUnboundedWaits = NoUnboundedWaitRule.rule();

    // ==================== Rule 17: One plugin manifest (root MANIFEST-001) ====================

    /**
     * One declaration: no plugin manifest at another place of the module than
     * {@code META-INF/brix/plugin-manifest.yaml}, in JSON or in YAML, no {@code BrixPlugin} provider without it, and no
     * such manifest without its provider (root BRX-RS-MANIFEST-001, MANIFEST-003, MANIFEST-011)
     */
    @ArchTest
    static final ArchRule onePluginManifest = PluginManifestResourceRule.rule();
}
