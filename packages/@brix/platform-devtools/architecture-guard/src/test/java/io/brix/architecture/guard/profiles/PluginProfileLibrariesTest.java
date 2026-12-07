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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import io.brix.architecture.guard.testsupport.CompiledModule;
import io.brix.samples.fixturealpha.core.AlphaPrice;
import io.brix.samples.fixturepersistence.server.ReachesDataItself;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.http.HttpClient;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves that each library rule of the plugin profile names the package the library really has: it refuses a module
 * that uses the library's classes by their real names. A rule that names the Maven group, as the OkHttp rule once did
 * ({@code com.squareup.okhttp3}), checks nothing and fails here.
 */
class PluginProfileLibrariesTest {

    private static final String MODULE_CLASS = "io.brix.samples.fixtureplugin.server.UsesLibrary";

    /** Every library rule of the profile and real class names of the library. */
    private static final Map<ArchRule, List<String>> LIBRARIES = new LinkedHashMap<>();

    static {
        LIBRARIES.put(PluginProfile.noReflection, List.of("org.springframework.cglib.proxy.Enhancer",
            "org.springframework.objenesis.ObjenesisStd", "org.springframework.asm.ClassReader",
            "org.springframework.aop.framework.ProxyFactory",
            "org.springframework.instrument.classloading.ShadowingClassLoader",
            "org.springframework.core.type.classreading.SimpleMetadataReaderFactory", "net.bytebuddy.ByteBuddy",
            "org.objectweb.asm.ClassReader", "org.objenesis.ObjenesisStd", "net.sf.cglib.proxy.Enhancer",
            "javassist.ClassPool", "org.apache.commons.lang3.reflect.FieldUtils",
            "org.apache.commons.beanutils.PropertyUtils", "org.apache.commons.beanutils2.PropertyUtils",
            "com.google.common.reflect.TypeToken", "org.reflections.Reflections", "io.github.classgraph.ClassGraph",
            "tools.jackson.databind.introspect.AnnotatedClass",
            "com.fasterxml.jackson.databind.introspect.AnnotatedClass",
            "kotlin.reflect.KClass", "org.aspectj.weaver.loadtime.Aj",
            "org.glassfish.jaxb.runtime.v2.runtime.reflect.Accessor", "org.springframework.util.ReflectionUtils",
            "org.springframework.util.ReflectionUtils$FieldCallback", "org.springframework.util.ClassUtils",
            "org.springframework.util.MethodInvoker", "org.springframework.beans.BeanUtils",
            "org.springframework.beans.BeanWrapper", "org.springframework.beans.BeanWrapperImpl",
            "org.springframework.beans.DirectFieldAccessor", "org.springframework.beans.PropertyAccessorFactory",
            "org.springframework.beans.support.ArgumentConvertingMethodInvoker",
            "org.springframework.core.MethodIntrospector", "org.springframework.core.io.support.SpringFactoriesLoader",
            "org.apache.commons.lang3.ClassUtils", "org.apache.commons.lang3.builder.ReflectionToStringBuilder",
            "org.apache.commons.lang3.builder.ReflectionDiffBuilder", "tools.jackson.databind.util.ClassUtil",
            "com.fasterxml.jackson.databind.util.ClassUtil", "io.swagger.v3.core.util.ReflectionUtils",
            "io.github.resilience4j.core.ClassUtils", "org.mapstruct.factory.Mappers"));
        LIBRARIES.put(PluginProfile.noUnmanagedThreads, List.of("org.springframework.scheduling.TaskScheduler",
            "org.springframework.scheduling.annotation.SchedulingConfigurer",
            "org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor",
            "org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler",
            "org.springframework.scheduling.support.CronTrigger",
            "org.springframework.scheduling.quartz.SchedulerFactoryBean", "org.springframework.core.task.TaskExecutor",
            "org.springframework.core.task.SimpleAsyncTaskExecutor",
            "org.springframework.core.task.VirtualThreadTaskExecutor",
            "org.springframework.boot.task.ThreadPoolTaskExecutorBuilder",
            "org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder",
            "org.springframework.boot.autoconfigure.task.TaskExecutionProperties",
            "org.springframework.util.concurrent.FutureUtils", "org.quartz.Scheduler",
            "org.quartz.impl.StdSchedulerFactory", "net.javacrumbs.shedlock.core.LockProvider",
            "org.jobrunr.scheduling.JobScheduler",
            "com.github.kagkarlsson.scheduler.Scheduler", "com.xxl.job.core.executor.impl.XxlJobSpringExecutor",
            "org.apache.shardingsphere.elasticjob.simple.job.SimpleJob",
            "tech.powerjob.worker.core.processor.sdk.BasicProcessor", "reactor.core.scheduler.Schedulers",
            "reactor.core.publisher.Mono", "io.reactivex.rxjava3.schedulers.Schedulers",
            "io.reactivex.schedulers.Schedulers", "rx.schedulers.Schedulers", "kotlinx.coroutines.Dispatchers",
            "io.vertx.core.Vertx", "akka.actor.ActorSystem", "org.apache.pekko.actor.ActorSystem",
            "com.google.common.util.concurrent.MoreExecutors", "com.google.common.util.concurrent.ThreadFactoryBuilder",
            "org.apache.tomcat.util.threads.ThreadPoolExecutor", "cn.hutool.core.thread.ThreadUtil",
            "cn.hutool.cron.CronUtil", "org.apache.commons.lang3.concurrent.BasicThreadFactory",
            "org.apache.commons.lang3.concurrent.BasicThreadFactory$Builder",
            "org.apache.commons.lang3.concurrent.TimedSemaphore",
            "org.apache.commons.lang3.concurrent.BackgroundInitializer",
            "org.apache.commons.lang3.concurrent.CallableBackgroundInitializer",
            "org.apache.commons.lang3.concurrent.MultiBackgroundInitializer",
            "io.github.resilience4j.core.ContextAwareScheduledThreadPoolExecutor",
            "io.github.resilience4j.core.NamingThreadFactory",
            "io.github.resilience4j.circuitbreaker.internal.SchedulerFactory",
            "io.github.resilience4j.bulkhead.ThreadPoolBulkhead",
            "io.github.resilience4j.bulkhead.internal.FixedThreadPoolBulkhead",
            "io.micrometer.core.instrument.util.NamedThreadFactory", "io.runtime.sdk.capability.SchedulingCapability",
            "io.runtime.sdk.capability.ScheduledTaskHandle"));
        LIBRARIES.put(PluginProfile.noSpringKafka, List.of("org.springframework.kafka.core.KafkaTemplate",
            "org.springframework.kafka.annotation.KafkaListener"));
        LIBRARIES.put(PluginProfile.noApacheKafka, List.of("org.apache.kafka.clients.producer.KafkaProducer",
            "org.apache.kafka.clients.admin.Admin"));
        LIBRARIES.put(PluginProfile.noSpringDataRedis, List.of("org.springframework.data.redis.core.StringRedisTemplate"));
        LIBRARIES.put(PluginProfile.noJedis, List.of("redis.clients.jedis.Jedis"));
        LIBRARIES.put(PluginProfile.noLettuce, List.of("io.lettuce.core.RedisClient"));
        LIBRARIES.put(PluginProfile.noRedisson, List.of("org.redisson.api.RedissonClient"));
        LIBRARIES.put(PluginProfile.noObjectStorageOrCloudSdk, List.of("io.minio.MinioClient",
            "software.amazon.awssdk.services.s3.S3Client", "com.amazonaws.services.s3.AmazonS3",
            "com.azure.storage.blob.BlobClient", "com.microsoft.azure.storage.CloudStorageAccount",
            "com.google.cloud.storage.Storage", "com.aliyun.oss.OSSClient", "com.aliyuncs.IAcsClient",
            "com.qcloud.cos.COSClient", "com.tencentcloudapi.common.AbstractClient", "com.obs.services.ObsClient",
            "com.huaweicloud.sdk.core.HcClient", "com.qiniu.storage.UploadManager"));
        LIBRARIES.put(PluginProfile.noJdbcDriverOrPool, List.of("org.postgresql.ds.PGSimpleDataSource",
            "com.mysql.cj.jdbc.MysqlDataSource", "org.mariadb.jdbc.MariaDbDataSource", "oracle.jdbc.OracleDriver",
            "com.microsoft.sqlserver.jdbc.SQLServerDataSource", "org.h2.jdbcx.JdbcDataSource",
            "dm.jdbc.driver.DmDriver", "com.kingbase8.ds.KBSimpleDataSource", "com.oceanbase.jdbc.Driver",
            "org.opengauss.Driver", "com.zaxxer.hikari.HikariDataSource", "com.alibaba.druid.pool.DruidDataSource",
            "org.apache.commons.dbcp2.BasicDataSource", "org.apache.tomcat.jdbc.pool.DataSource",
            "com.mchange.v2.c3p0.ComboPooledDataSource"));
        LIBRARIES.put(PluginProfile.noOtherHttpClients, List.of("org.apache.http.client.HttpClient",
            "org.apache.hc.client5.http.classic.HttpClient", "feign.Feign", "retrofit2.Retrofit",
            "io.netty.bootstrap.Bootstrap", "reactor.netty.http.client.HttpClient",
            "org.asynchttpclient.AsyncHttpClient", "org.eclipse.jetty.client.HttpClient", "cn.hutool.http.HttpUtil",
            "org.springframework.http.client.ClientHttpRequestFactory",
            "org.springframework.web.service.invoker.HttpServiceProxyFactory"));
        LIBRARIES.put(PluginProfile.noSpringAmqp, List.of("org.springframework.amqp.core.AmqpTemplate",
            "org.springframework.amqp.rabbit.annotation.RabbitListener"));
        LIBRARIES.put(PluginProfile.noRestTemplate, List.of("org.springframework.web.client.RestTemplate",
            "org.springframework.web.client.RestClient"));
        LIBRARIES.put(PluginProfile.noWebClient, List.of("org.springframework.web.reactive.function.client.WebClient"));
        LIBRARIES.put(PluginProfile.noOpenFeign, List.of("org.springframework.cloud.openfeign.FeignClient"));
        LIBRARIES.put(PluginProfile.noOkHttp, List.of("okhttp3.OkHttpClient", "okhttp3.Request"));
        LIBRARIES.put(PluginProfile.noDirectJwtUsage, List.of("io.jsonwebtoken.Jwts", "com.nimbusds.jwt.SignedJWT",
            "com.nimbusds.jose.JWSObject", "com.nimbusds.openid.connect.sdk.claims.IDTokenClaimsSet",
            "org.jose4j.jwt.consumer.JwtConsumer", "org.springframework.security.oauth2.jwt.NimbusJwtDecoder",
            "org.springframework.security.oauth2.jose.jws.SignatureAlgorithm",
            "org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken"));
        LIBRARIES.put(PluginProfile.noDirectAuth0Usage, List.of("com.auth0.jwt.JWT", "com.auth0.jwk.JwkProvider"));
        LIBRARIES.put(PluginProfile.noDirectCryptoUsage,
            List.of("org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder"));
        LIBRARIES.put(PluginProfile.noDirectOAuth2ClientUsage,
            List.of("org.springframework.security.oauth2.client.OAuth2AuthorizedClient"));
        LIBRARIES.put(PluginProfile.noDirectKafkaTemplateUsage, List.of("org.springframework.kafka.core.KafkaTemplate"));
        LIBRARIES.put(PluginProfile.noDirectRabbitTemplateUsage,
            List.of("org.springframework.amqp.rabbit.core.RabbitTemplate"));
        LIBRARIES.put(PluginProfile.noDirectKafkaProducerUsage, List.of("org.apache.kafka.clients.producer.KafkaProducer"));
        LIBRARIES.put(PluginProfile.noDirectStreamBridgeUsage,
            List.of("org.springframework.cloud.stream.function.StreamBridge"));
        LIBRARIES.put(PluginProfile.noDirectJmsTemplateUsage, List.of("org.springframework.jms.core.JmsTemplate"));
        LIBRARIES.put(PluginProfile.noBrokerSdkDependencies, List.of("org.apache.kafka.clients.consumer.KafkaConsumer",
            "org.springframework.kafka.listener.MessageListener", "com.rabbitmq.client.Channel",
            "org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer",
            "org.springframework.cloud.stream.messaging.Source", "org.springframework.jms.annotation.JmsListener",
            "org.springframework.jms.listener.DefaultMessageListenerContainer", "jakarta.jms.Session",
            "javax.jms.Session"));
        LIBRARIES.put(PluginProfile.noJdbcApi, List.of("org.springframework.jdbc.core.JdbcTemplate",
            "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate",
            "org.springframework.jdbc.core.simple.JdbcClient", "org.springframework.jdbc.datasource.DataSourceUtils"));
        LIBRARIES.put(PluginProfile.noOtherDataAccessApi, List.of(
            "org.springframework.orm.ObjectOptimisticLockingFailureException",
            "org.springframework.orm.jpa.JpaTransactionManager", "org.springframework.dao.DataIntegrityViolationException",
            "org.flywaydb.core.Flyway", "liquibase.Liquibase", "org.jooq.DSLContext", "org.apache.ibatis.session.SqlSession",
            "org.mybatis.spring.SqlSessionTemplate", "com.baomidou.mybatisplus.core.mapper.BaseMapper",
            "com.querydsl.jpa.impl.JPAQueryFactory", "org.eclipse.persistence.jpa.JpaEntityManager",
            "org.apache.openjpa.persistence.OpenJPAEntityManager", "io.r2dbc.spi.ConnectionFactory",
            "io.runtime.sdk.capability.DatabaseCapability"));
        LIBRARIES.put(PluginProfile.noSpringTransactionApi, List.of(
            "org.springframework.transaction.support.TransactionTemplate",
            "org.springframework.transaction.PlatformTransactionManager",
            "org.springframework.transaction.support.TransactionSynchronizationManager",
            "jakarta.transaction.UserTransaction", "javax.transaction.UserTransaction"));
        LIBRARIES.put(PluginProfile.noContainerManagedPersistence, List.of(
            "org.springframework.data.jpa.repository.config.JpaRepositoryConfigExtension",
            "org.springframework.data.repository.config.BootstrapMode",
            "org.springframework.data.jpa.repository.support.JpaRepositoryFactory",
            "org.springframework.data.jpa.repository.support.JpaRepositoryFactoryBean",
            "org.springframework.data.jpa.repository.support.SimpleJpaRepository",
            "org.springframework.data.repository.core.support.RepositoryFactorySupport",
            "org.springframework.data.repository.support.Repositories",
            "org.springframework.boot.persistence.autoconfigure.EntityScanPackages",
            "org.springframework.boot.persistence.autoconfigure.EntityScanner",
            "org.springframework.boot.autoconfigure.domain.EntityScanPackages"));
        LIBRARIES.put(PluginProfile.noPersistenceApiOutsideWhitelist, List.of("jakarta.persistence.EntityManager",
            "jakarta.persistence.EntityManagerFactory", "jakarta.persistence.Persistence",
            "jakarta.persistence.OptimisticLockException", "javax.persistence.EntityManager", "org.hibernate.Session",
            "org.hibernate.StatelessSession", "org.hibernate.exception.ConstraintViolationException",
            "org.springframework.data.domain.PageImpl", "org.springframework.data.domain.Example",
            "org.springframework.data.jpa.repository.QueryRewriter",
            "org.springframework.data.repository.query.QueryLookupStrategy"));
    }

    @Test
    @DisplayName("Each library rule refuses a module that uses the library by its real class names")
    void eachLibraryRuleKnowsTheRealPackage(@TempDir Path directory) throws IOException {
        for (Map.Entry<ArchRule, List<String>> rule : LIBRARIES.entrySet()) {
            for (String library : rule.getValue()) {
                JavaClasses module = CompiledModule.using(Files.createTempDirectory(directory, "module"), MODULE_CLASS,
                    library);

                AssertionError error = assertThrows(AssertionError.class, () -> rule.getKey().check(module),
                    library + " passes: " + rule.getKey().getDescription());
                assertTrue(error.getMessage().contains(library), error.getMessage());
            }
        }
    }

    @Test
    @DisplayName("Spring's and the schedulers' annotations that schedule or run work on another thread are refused by "
        + "real names, on a class and on a method")
    void schedulingAnnotationsAreRefused(@TempDir Path directory) throws IOException {
        for (String annotation : List.of("org.springframework.scheduling.annotation.EnableScheduling",
                "org.springframework.scheduling.annotation.EnableAsync",
                "net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock")) {
            JavaClasses module = CompiledModule.annotatedWith(Files.createTempDirectory(directory, "module"), MODULE_CLASS,
                annotation);

            AssertionError error = assertThrows(AssertionError.class,
                () -> PluginProfile.noUnmanagedThreads.check(module), annotation);
            assertTrue(error.getMessage().contains("<" + annotation + ">"), error.getMessage());
        }
        for (String annotation : List.of("org.springframework.scheduling.annotation.Scheduled",
                "org.springframework.scheduling.annotation.Schedules",
                "org.springframework.scheduling.annotation.Async",
                "net.javacrumbs.shedlock.spring.annotation.SchedulerLock", "com.xxl.job.core.handler.annotation.XxlJob",
                "org.jobrunr.jobs.annotations.Job", "org.jobrunr.jobs.annotations.Recurring")) {
            JavaClasses module = CompiledModule.withMethodAnnotatedWith(Files.createTempDirectory(directory, "module"),
                MODULE_CLASS, annotation);

            AssertionError error = assertThrows(AssertionError.class,
                () -> PluginProfile.noUnmanagedThreads.check(module), annotation);
            assertTrue(error.getMessage().contains(MODULE_CLASS + ".run()> is annotated with <" + annotation + ">"),
                error.getMessage());
        }
    }

    @Test
    @DisplayName("Spring's and JTA's @Transactional and Spring's transactional event listener are refused by real names")
    void transactionAnnotationsAreRefused(@TempDir Path directory) throws IOException {
        for (String annotation : List.of("org.springframework.transaction.annotation.Transactional",
                "jakarta.transaction.Transactional", "javax.transaction.Transactional",
                "org.springframework.transaction.event.TransactionalEventListener")) {
            JavaClasses module = CompiledModule.annotatedWith(Files.createTempDirectory(directory, "module"), MODULE_CLASS,
                annotation);

            AssertionError error = assertThrows(AssertionError.class,
                () -> PluginProfile.noSpringTransactionApi.check(module), annotation);
            assertTrue(error.getMessage().contains("<" + annotation + ">"), error.getMessage());
        }
    }

    @Test
    @DisplayName("The container's repository, entity scan and component scan annotations are refused by real names")
    void containerAnnotationsAreRefused(@TempDir Path directory) throws IOException {
        for (String annotation : List.of("org.springframework.data.jpa.repository.config.EnableJpaRepositories",
                "org.springframework.data.jpa.repository.config.EnableJpaAuditing",
                "org.springframework.boot.persistence.autoconfigure.EntityScan",
                "org.springframework.boot.autoconfigure.domain.EntityScan", "org.springframework.stereotype.Repository",
                "org.springframework.context.annotation.ComponentScan",
                "org.springframework.context.annotation.ComponentScans")) {
            JavaClasses module = CompiledModule.annotatedWith(Files.createTempDirectory(directory, "module"), MODULE_CLASS,
                annotation);

            AssertionError error = assertThrows(AssertionError.class,
                () -> PluginProfile.noContainerManagedPersistence.check(module), annotation);
            assertTrue(error.getMessage().contains("<" + annotation + ">"), error.getMessage());
        }
    }

    @Test
    @DisplayName("Persistence annotations outside the whitelist are refused by real names")
    void persistenceAnnotationsOutsideWhitelistAreRefused(@TempDir Path directory) throws IOException {
        for (String annotation : List.of("jakarta.persistence.GeneratedValue", "jakarta.persistence.Lob",
                "jakarta.persistence.ElementCollection", "jakarta.persistence.CollectionTable",
                "jakarta.persistence.SequenceGenerator", "jakarta.persistence.EntityListeners",
                "jakarta.persistence.NamedQuery", "jakarta.persistence.PrimaryKeyJoinColumn", "javax.persistence.Entity",
                "org.hibernate.annotations.CreationTimestamp", "org.hibernate.annotations.Filter",
                "org.springframework.data.jpa.repository.EntityGraph", "org.springframework.data.jpa.repository.QueryHints",
                "org.springframework.data.annotation.CreatedDate", "org.springframework.data.web.PageableDefault",
                "org.springframework.data.repository.NoRepositoryBean")) {
            JavaClasses module = CompiledModule.annotatedWith(Files.createTempDirectory(directory, "module"), MODULE_CLASS,
                annotation);

            AssertionError error = assertThrows(AssertionError.class,
                () -> PluginProfile.noPersistenceApiOutsideWhitelist.check(module), annotation);
            assertTrue(error.getMessage().contains("<" + annotation + ">"), error.getMessage());
        }
    }

    @Test
    @DisplayName("Everything DATA-024 whitelists passes by its real name, annotations and types")
    void whitelistedPersistenceApiPasses(@TempDir Path directory) throws IOException {
        for (String annotation : List.of("Entity", "Table", "Index", "UniqueConstraint", "MappedSuperclass", "Id",
                "EmbeddedId", "Column", "Embeddable", "Embedded", "Enumerated", "Version", "Convert", "Converts", "Converter",
                "Transient", "PrePersist", "PreUpdate", "PreRemove", "PostPersist", "PostUpdate", "PostRemove", "PostLoad",
                "ManyToOne", "OneToMany", "OneToOne", "JoinColumn", "ManyToMany", "JoinColumns", "JoinTable", "MapsId",
                "OrderBy", "OrderColumn", "ForeignKey", "metamodel.StaticMetamodel")) {
            String name = "jakarta.persistence." + annotation;
            JavaClasses module = CompiledModule.annotatedWith(Files.createTempDirectory(directory, "module"), MODULE_CLASS,
                name);
            assertDoesNotThrow(() -> PluginProfile.noPersistenceApiOutsideWhitelist.check(module), name);
        }
        for (String annotation : List.of("org.springframework.data.jpa.repository.Query",
                "org.springframework.data.jpa.repository.Modifying", "org.springframework.data.jpa.repository.Lock",
                "org.springframework.data.repository.query.Param")) {
            JavaClasses module = CompiledModule.annotatedWith(Files.createTempDirectory(directory, "module"), MODULE_CLASS,
                annotation);
            assertDoesNotThrow(() -> PluginProfile.noPersistenceApiOutsideWhitelist.check(module), annotation);
        }
        for (String type : List.of("jakarta.persistence.EnumType", "jakarta.persistence.AttributeConverter",
                "jakarta.persistence.LockModeType", "jakarta.persistence.FetchType", "jakarta.persistence.CascadeType",
                "jakarta.persistence.ConstraintMode", "jakarta.persistence.criteria.CriteriaBuilder",
                "jakarta.persistence.criteria.Predicate", "jakarta.persistence.metamodel.SingularAttribute",
                "org.hibernate.type.SqlTypes", "org.springframework.data.repository.Repository",
                "org.springframework.data.repository.CrudRepository", "org.springframework.data.repository.ListCrudRepository",
                "org.springframework.data.repository.PagingAndSortingRepository",
                "org.springframework.data.repository.ListPagingAndSortingRepository",
                "org.springframework.data.jpa.repository.JpaRepository",
                "org.springframework.data.jpa.repository.JpaSpecificationExecutor", "org.springframework.data.domain.Pageable",
                "org.springframework.data.domain.PageRequest", "org.springframework.data.domain.Sort",
                "org.springframework.data.domain.Page", "org.springframework.data.domain.Slice",
                "org.springframework.data.domain.Persistable", "org.springframework.data.jpa.domain.Specification")) {
            JavaClasses module = CompiledModule.using(Files.createTempDirectory(directory, "module"), MODULE_CLASS, type);
            assertDoesNotThrow(() -> PluginProfile.noPersistenceApiOutsideWhitelist.check(module), type);
        }
    }

    @Test
    @DisplayName("Jackson's TypeFactory is refused by its real names when it finds a class by its name, called or "
        + "referenced, and building a type passes")
    void typeFactoryFindingAClassIsRefused(@TempDir Path directory) throws IOException {
        for (String owner : List.of("tools.jackson.databind.type.TypeFactory",
                "com.fasterxml.jackson.databind.type.TypeFactory")) {
            for (String method : List.of("findClass", "classForName")) {
                String member = owner + "." + method + "(java.lang.String)>";
                JavaClasses called = CompiledModule.calling(Files.createTempDirectory(directory, "module"),
                    MODULE_CLASS, owner, method);
                AssertionError error = assertThrows(AssertionError.class,
                    () -> PluginProfile.noReflection.check(called), member);
                assertTrue(error.getMessage().contains("calls method <" + member), error.getMessage());

                JavaClasses referenced = CompiledModule.referencing(Files.createTempDirectory(directory, "module"),
                    MODULE_CLASS, owner, method);
                error = assertThrows(AssertionError.class, () -> PluginProfile.noReflection.check(referenced), member);
                assertTrue(error.getMessage().contains("references method <" + member), error.getMessage());
            }
            JavaClasses builds = CompiledModule.calling(Files.createTempDirectory(directory, "module"), MODULE_CLASS,
                owner, "constructType");
            assertDoesNotThrow(() -> PluginProfile.noReflection.check(builds), owner + ".constructType");
        }
    }

    @Test
    @DisplayName("The JDK's JDBC is refused by its real packages, java.sql and javax.sql")
    void jdkJdbcIsRefused() {
        JavaClasses module = new ClassFileImporter().importClasses(ReachesDataItself.class);

        AssertionError error = assertThrows(AssertionError.class, () -> PluginProfile.noJdbcApi.check(module));
        assertTrue(error.getMessage().contains("<" + Connection.class.getName() + ">"), error.getMessage());
        assertTrue(error.getMessage().contains("<" + DataSource.class.getName()), error.getMessage());
    }

    @Test
    @DisplayName("The JDK's HTTP client is refused by its real package too")
    void jdkHttpClientIsRefused() {
        JavaClasses module = new ClassFileImporter().importClasses(UsesJdkHttpClient.class);

        AssertionError error = assertThrows(AssertionError.class, () -> PluginProfile.noJdkHttpClient.check(module));
        assertTrue(error.getMessage().contains(HttpClient.class.getName()), error.getMessage());
    }

    @Test
    @DisplayName("The JDK's URL connections, opened URLs, sockets and channels are refused, building a URI or URL is not")
    void jdkConnectionsAreRefused() {
        for (Class<?> opens : List.of(ReadsUrlConnection.class, OpensUrlConnection.class, OpensUrlStream.class,
                GetsUrlContent.class, OpensSocket.class, OpensSocketChannel.class, OpensDatagramChannel.class)) {
            JavaClasses module = new ClassFileImporter().importClasses(opens);

            AssertionError error = assertThrows(AssertionError.class,
                () -> PluginProfile.noOtherHttpClients.check(module), opens.getName());
            assertTrue(error.getMessage().contains(opens.getName()), error.getMessage());
        }
        JavaClasses addresses = new ClassFileImporter().importClasses(BuildsAddress.class);
        assertDoesNotThrow(() -> PluginProfile.noOtherHttpClients.check(addresses));
    }

    @Test
    @DisplayName("A module that uses only the JDK passes every library rule")
    void jdkOnlyPasses() {
        JavaClasses module = new ClassFileImporter().importClasses(AlphaPrice.class);

        assertEquals(31, LIBRARIES.size());
        LIBRARIES.keySet().forEach(rule -> assertDoesNotThrow(() -> rule.check(module), rule.getDescription()));
    }

    /** A plugin class that reads from a URL connection it is handed: forbidden. */
    private static final class ReadsUrlConnection {

        InputStream read(URLConnection connection) throws IOException {
            return connection.getInputStream();
        }
    }

    /** A plugin class that opens a URL connection without naming its type: forbidden. */
    private static final class OpensUrlConnection {

        Object open(URL url) throws IOException {
            return url.openConnection();
        }
    }

    /** A plugin class that opens a URL's stream: forbidden. */
    private static final class OpensUrlStream {

        InputStream open(URL url) throws IOException {
            return url.openStream();
        }
    }

    /** A plugin class that fetches what a URL names: forbidden. */
    private static final class GetsUrlContent {

        Object content(URL url) throws IOException {
            return url.getContent();
        }
    }

    /** A plugin class that opens a socket: forbidden (root A-24). */
    private static final class OpensSocket {

        Object open(String host) throws IOException {
            return new Socket(host, 80);
        }
    }

    /** A plugin class that opens a socket channel: forbidden (root A-24). */
    private static final class OpensSocketChannel {

        Object open() throws IOException {
            return SocketChannel.open();
        }
    }

    /** A plugin class that opens a datagram channel: forbidden (root A-24). */
    private static final class OpensDatagramChannel {

        Object open() throws IOException {
            return DatagramChannel.open();
        }
    }

    /** A plugin class that only builds an address: allowed. */
    private static final class BuildsAddress {

        URL address(String path) throws IOException {
            URL url = URI.create("https://example.test").resolve(path).toURL();
            return url.getHost().isEmpty() ? null : url;
        }
    }

    /** A plugin class that opens the JDK's HTTP client: forbidden. */
    private static final class UsesJdkHttpClient {

        HttpClient client() {
            return HttpClient.newHttpClient();
        }
    }
}
