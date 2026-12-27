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
package io.infra.adapter.persistence.jpa.config;

import java.lang.reflect.Member;
import java.util.List;

import javax.sql.DataSource;

import jakarta.persistence.EntityManagerFactory;

import org.hibernate.cfg.AvailableSettings;
import org.hibernate.engine.spi.SessionImplementor;
import org.springframework.beans.factory.InjectionPoint;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.ClassUtils;

import io.infra.adapter.persistence.jpa.ConnectionAcquisition;
import io.infra.adapter.persistence.jpa.ConnectionPoolBudget;
import io.infra.adapter.persistence.jpa.OwnerPersistenceUnits;
import io.runtime.orchestrator.event.EventInboxStore;
import io.runtime.orchestrator.command.OwnerCommandIdempotency;
import io.runtime.orchestrator.endpoint.OwnerEndpointIdempotency;
import io.runtime.orchestrator.event.BestEffortEventSender;
import io.runtime.orchestrator.outbox.MessageOperationAudit;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.PolicyAuditWriter;
import io.runtime.orchestrator.query.QueryRuntime;
import io.runtime.orchestrator.task.TaskRunClaims;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.IdGeneratorCapability;
import io.runtime.sdk.capability.PersistenceCapability;

/**
 * Provides owner-scoped persistence on top of the host's JPA persistence unit.
 *
 * <p>The runtime obtains owner persistence through {@link OwnerPersistenceProvider}. Platform modules
 * that are still assembled by the framework container receive their owner's
 * {@link PersistenceCapability} through injection; the owner is derived from the artifact of the
 * injecting class, so a module can only ever receive its own owner's capability.</p>
 */
@AutoConfiguration(after = HibernateJpaAutoConfiguration.class)
@ConditionalOnClass({EntityManagerFactory.class, JpaRepositoryFactory.class, SessionImplementor.class})
@ConditionalOnBean({EntityManagerFactory.class, PlatformTransactionManager.class, DataSource.class})
@EnableConfigurationProperties(PersistenceProperties.class)
public class JpaPersistenceAutoConfiguration {

    /** What keeps an entity manager open for a whole request. Without Spring Web on the class path neither loads. */
    private static final List<String> OPEN_IN_VIEW = List.of(
        "org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor",
        "org.springframework.orm.jpa.support.OpenEntityManagerInViewFilter");

    /**
     * Owner persistence registry, also exposed to the runtime as {@link OwnerPersistenceProvider}.
     *
     * @param beans the Host's beans, which must not keep an entity manager open for every request
     * @param entityManagerFactory shared persistence unit
     * @param transactionManager JPA transaction manager of the shared persistence unit
     * @param dataSource data source of the shared persistence unit
     * @param properties adapter settings
     * @return the owner persistence registry
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(OwnerPersistenceProvider.class)
    public OwnerPersistenceUnits ownerPersistenceUnits(
            ListableBeanFactory beans,
            EntityManagerFactory entityManagerFactory,
            PlatformTransactionManager transactionManager,
            DataSource dataSource,
            PersistenceProperties properties,
            ObjectProvider<BestEffortEventSender> bestEffort) {
        refuseOpenEntityManagerInView(beans);
        if (!(transactionManager instanceof JpaTransactionManager jpaTransactionManager)) {
            throw new IllegalStateException("Owner persistence requires a JpaTransactionManager, found "
                + transactionManager.getClass().getName());
        }
        return new OwnerPersistenceUnits(
            entityManagerFactory,
            jpaTransactionManager,
            dataSource,
            properties.getTransactionTimeout(),
            ClassUtils.getDefaultClassLoader(),
            bestEffort::getObject);
    }

    /**
     * Refuses a Host that keeps an entity manager open for every request, as Spring Boot does unless told otherwise.
     * The owners' units of work in one request would share its persistence context and its connection (root
     * BRX-RS-DATA-028, DATA-029), and the connection would stay taken until the answer is written. A Host that opens
     * one another way, such as by a registration of the filter, starts, and the first unit of work is refused.
     */
    private static void refuseOpenEntityManagerInView(ListableBeanFactory beans) {
        for (String type : OPEN_IN_VIEW) {
            if (ClassUtils.isPresent(type, null)
                    && beans.getBeanNamesForType(ClassUtils.resolveClassName(type, null), true, false).length > 0) {
                throw new IllegalStateException("The Host keeps an entity manager open for every request, by an "
                    + ClassUtils.getShortName(type) + ", which its owners' units of work would share: set"
                    + " spring.jpa.open-in-view to false, and remove a bean of this type that is the Host's own");
            }
        }
    }

    /**
     * The runtime policy audit writer, a registered custodian of the platform audit table (root
     * BRX-RS-DATA-045, DATA-047).
     *
     * @param ownerPersistenceUnits owner persistence registry, which knows the active manifests
     * @param ids the Host's id generator, the id source the platform audit owner also uses
     * @return the writer; it covers no action when no owner registers it
     */
    /**
     * The command providers' business idempotency records (root BRX-RS-MESSAGE-014; Kafka design §14 K22).
     *
     * @param ownerPersistenceUnits owner persistence registry, which knows the active manifests
     * @return the idempotency store
     */
    @Bean
    @ConditionalOnMissingBean
    public OwnerCommandIdempotency ownerCommandIdempotency(OwnerPersistenceUnits ownerPersistenceUnits) {
        return ownerPersistenceUnits.commandIdempotency();
    }

    /**
     * The answers the runtime replays for endpoints that declare {@code idempotency.mode: required} (standard-link
     * plan point 10a).
     *
     * @param ownerPersistenceUnits the owners' persistence
     * @return the owners' endpoint idempotency tables
     */
    @Bean
    @ConditionalOnMissingBean
    public OwnerEndpointIdempotency ownerEndpointIdempotency(OwnerPersistenceUnits ownerPersistenceUnits) {
        return ownerPersistenceUnits.endpointIdempotency();
    }

    /**
     * The owners' task-run tables, in which the runtime's scheduler claims the triggers of tasks that run on one host
     * (standard-link plan L6.4).
     *
     * @param ownerPersistenceUnits owner persistence registry, which knows the active manifests
     * @return the claims
     */
    @Bean
    @ConditionalOnMissingBean(TaskRunClaims.class)
    public TaskRunClaims ownerTaskRunClaims(OwnerPersistenceUnits ownerPersistenceUnits) {
        return ownerPersistenceUnits.taskRunClaims();
    }

    /**
     * The owners' persistent event inboxes, which the runtime's in-process event delivery writes in each
     * subscriber's transaction (root BRX-RS-MESSAGE-025, P4 design D11).
     *
     * @param ownerPersistenceUnits owner persistence registry, which knows the active manifests
     * @return the event inbox store
     */
    @Bean
    @ConditionalOnBean(OwnerPersistenceUnits.class)
    @ConditionalOnMissingBean(EventInboxStore.class)
    public EventInboxStore eventInboxStore(OwnerPersistenceUnits ownerPersistenceUnits) {
        return ownerPersistenceUnits.eventInboxStore();
    }

    @Bean
    @ConditionalOnBean(OwnerPersistenceUnits.class)
    @ConditionalOnMissingBean(PolicyAuditWriter.class)
    public PolicyAuditWriter policyAuditWriter(
            OwnerPersistenceUnits ownerPersistenceUnits, ObjectProvider<IdGeneratorCapability> ids) {
        return ownerPersistenceUnits.policyAuditWriter(ids::getIfAvailable);
    }

    /**
     * Records operators' replays, discards and republishes of messages in the platform audit (Kafka design D33).
     *
     * @param ownerPersistenceUnits owner persistence registry, which knows the active manifests
     * @param ids the Host's id generator
     * @return the audit of message operations
     */
    @Bean
    @ConditionalOnBean(OwnerPersistenceUnits.class)
    @ConditionalOnMissingBean(MessageOperationAudit.class)
    public MessageOperationAudit messageOperationAudit(
            OwnerPersistenceUnits ownerPersistenceUnits, ObjectProvider<IdGeneratorCapability> ids) {
        return ownerPersistenceUnits.messageOperationAudit(ids::getIfAvailable);
    }

    /**
     * The persistence capability of the owner that packages the injecting class.
     *
     * @param injectionPoint where the capability is injected
     * @param ownerPersistenceUnits owner persistence registry
     * @return the injecting owner's persistence capability
     */
    @Bean
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    public PersistenceCapability ownerScopedPersistenceCapability(
            InjectionPoint injectionPoint,
            OwnerPersistenceUnits ownerPersistenceUnits) {
        Member member = injectionPoint.getMember();
        return ownerPersistenceUnits.forComponent(member.getDeclaringClass());
    }

    /**
     * The outbox event bus of the owner that packages the injecting class (P4 design D13): CRITICAL and
     * STANDARD events go to the owner's {@code data.outbox} in its own transaction.
     *
     * <p>It is injected only where {@code @Qualifier("ownerOutboxEventBus")} asks for it. Plain
     * {@link EventBusCapability} injection points do not see it, so the Host's guard, which refuses a bus they
     * can take, lets it be: the Host has no event bus of its own (standard-link plan D249, D259).</p>
     *
     * @param injectionPoint where the bus is injected
     * @param ownerPersistenceUnits owner persistence registry
     * @return the injecting owner's outbox event bus
     */
    @Bean(defaultCandidate = false)
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    public EventBusCapability ownerOutboxEventBus(
            InjectionPoint injectionPoint,
            OwnerPersistenceUnits ownerPersistenceUnits) {
        return ownerPersistenceUnits.eventBusForComponent(injectionPoint.getMember().getDeclaringClass());
    }

    /**
     * Keeps connections of the Host's pool for work that starts inside other work, warns at startup when the pool
     * is clearly too small for the work that holds connections (query design §5.8 items 4 and 6), and refuses one whose
     * connections are given up while a transaction may still run (waits and connections design §3.6).
     *
     * @param dataSource the Host's data source
     * @param properties adapter settings, with the time limit of the owners' transactions
     * @param ownerPersistenceUnits owner persistence registry, which knows the active manifests
     * @param queries the Host's query runtime, if any
     * @param acquisition how Hibernate takes connections, unless it uses the pool itself
     * @return the set-up, run once every singleton exists and before the relays, the consumers and the endpoints start
     */
    @Bean
    @ConditionalOnBean(OwnerPersistenceUnits.class)
    public SmartInitializingSingleton connectionPoolBudget(
            DataSource dataSource,
            PersistenceProperties properties,
            OwnerPersistenceUnits ownerPersistenceUnits,
            ObjectProvider<QueryRuntime> queries,
            ObjectProvider<ConnectionAcquisition> acquisition) {
        return () -> {
            ConnectionPoolBudget.checkReadLimit(dataSource, properties.getTransactionTimeout());
            ownerPersistenceUnits.setConnectionsForNewWork(ConnectionPoolBudget.apply(dataSource,
                ownerPersistenceUnits.connectionDemand(),
                ownerPersistenceUnits.longestQueryChain(queries.getIfAvailable(QueryRuntime::unconfigured).maxDepth()),
                acquisition.getIfAvailable()));
        };
    }

    /**
     * Owner units of work take a pooled connection only for their first statement and wait for one no longer than the
     * call they run in has left, and new work leaves connections for work already begun (query design §5.8 items 2, 3
     * and 6).
     *
     * <p>Hibernate gets the lazy data source; the transaction manager and the adapter's JDBC access keep the pool,
     * and in a transaction both use the session's one connection. {@code brix.persistence.lazy-connections=false}
     * gives Hibernate the pool itself again, with none of this; the runtime can then not take back the connections of a
     * call that does not end in its time either (waits and connections design §2).</p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(HibernatePropertiesCustomizer.class)
    @ConditionalOnProperty(prefix = "brix.persistence", name = "lazy-connections", havingValue = "true",
        matchIfMissing = true)
    static class LazyConnectionsConfiguration {

        @Bean(destroyMethod = "close")
        @ConditionalOnMissingBean
        ConnectionAcquisition connectionAcquisition() {
            return new ConnectionAcquisition();
        }

        @Bean
        HibernatePropertiesCustomizer lazyConnections(DataSource dataSource, ConnectionAcquisition acquisition) {
            DataSource lazy = acquisition.lazy(dataSource);
            return properties -> properties.put(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, lazy);
        }
    }

    /**
     * A flush writes the rows that were changed by the full name of their entity class and then by id, whatever the
     * order they were read in, so two units of work that change some of the same rows, each in one flush, lock them in
     * one order and do not deadlock (standard-link plan item 10 of 22). Only the updates of one flush are ordered: what
     * an owner deletes, writes in an earlier flush or changes with a bulk statement keeps the order of its own calls.
     *
     * <p>A Host that sets {@code spring.jpa.properties.hibernate.order_updates} itself keeps its value. An environment
     * variable cannot set it: Spring Boot makes {@code hibernate.order.updates} of its name.</p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(HibernatePropertiesCustomizer.class)
    static class FlushOrderConfiguration {

        @Bean
        HibernatePropertiesCustomizer changedRowsInTheOrderOfTheirIds() {
            return properties -> properties.putIfAbsent(AvailableSettings.ORDER_UPDATES, true);
        }
    }
}
