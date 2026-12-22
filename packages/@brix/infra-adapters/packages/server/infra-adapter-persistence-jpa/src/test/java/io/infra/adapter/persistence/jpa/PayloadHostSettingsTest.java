/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;

import io.infra.adapter.persistence.jpa.config.JpaPersistenceAutoConfiguration;
import io.infra.adapter.persistence.jpa.config.TenantStatementVerifierAutoConfiguration;
import io.runtime.orchestrator.command.CommandSender;
import io.runtime.orchestrator.command.OutgoingCommand;
import io.runtime.orchestrator.event.BestEffortEventSender;
import io.runtime.orchestrator.event.conformance.PayloadVectors;
import io.runtime.orchestrator.event.conformance.PayloadWiring;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.orchestrator.persistence.TenantScopes;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.command.CommandType;
import io.runtime.sdk.event.EventScope;
import io.runtime.sdk.event.IntegrationEvent;

/**
 * The payloads an owner's buses write do not follow the host's Jackson configuration: no {@code spring.jackson.*}
 * property, customizer or other mapper of the host changes them (standard-link plan D231, D233, D234). The host is
 * one like the platform's, whose starter customizes Spring Boot's mapper, and each case first shows that its own
 * mapper writes the payload otherwise.
 */
class PayloadHostSettingsTest {

    private static final String OWNER = "test-owner";
    private static final String OUTBOX = "test_owner_outbox";
    private static final String TENANT = "910001";

    /** What the host's mapper writes for the payload vector without any setting of its own. */
    private static final String HOST_DEFAULT = hostWrites(new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
        .withBean("platformStarterCustomizer", JsonMapperBuilderCustomizer.class, PlatformStarterCustomizer::new));

    private final List<CanonicalOutboxMessage> bestEffort = new CopyOnWriteArrayList<>();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(
            JacksonAutoConfiguration.class,
            DataSourceAutoConfiguration.class,
            TenantStatementVerifierAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            JpaPersistenceAutoConfiguration.class))
        .withPropertyValues(
            "spring.datasource.url=jdbc:h2:mem:payload-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            "spring.jpa.hibernate.ddl-auto=create-drop")
        .withBean("platformStarterCustomizer", JsonMapperBuilderCustomizer.class, PlatformStarterCustomizer::new)
        .withBean(BestEffortEventSender.class, () -> bestEffort::add);

    /** What the platform's starter does to Spring Boot's mapper, before the host's {@code spring.jackson.*}. */
    static final class PlatformStarterCustomizer implements JsonMapperBuilderCustomizer, Ordered {

        @Override
        public void customize(JsonMapper.Builder builder) {
            builder.configureForJackson2()
                .enable(MapperFeature.DETECT_PARAMETER_NAMES)
                .disable(MapperFeature.DEFAULT_VIEW_INCLUSION)
                .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(DateTimeFeature.WRITE_DURATIONS_AS_TIMESTAMPS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }

    /** A tenant fact the owner's outbox records, of a type whose schema describes the payload vector. */
    static final class ChargeRecordedEvent extends IntegrationEvent {
        ChargeRecordedEvent() {
            super(Long.parseLong(TENANT));
        }

        @Override
        public String eventTypeId() {
            return "ChargeRecorded";
        }

        @Override
        public String getRoutingKey() {
            return "member-7";
        }

        @Override
        public Object payload() {
            return PayloadVectors.CHARGE;
        }
    }

    /** A BEST_EFFORT event of the same schema, which leaves after the commit without an outbox row. */
    static final class ChargeNoticedEvent extends IntegrationEvent {
        ChargeNoticedEvent() {
            super(EventScope.PLATFORM);
        }

        @Override
        public String eventTypeId() {
            return "ChargeNoticed";
        }

        @Override
        public String getRoutingKey() {
            return "heartbeat";
        }

        @Override
        public Object payload() {
            return PayloadVectors.CHARGE;
        }
    }

    /**
     * Each property changes what the host's mapper writes for the payload vector. {@code
     * spring.jackson.mapper.sort-properties-alphabetically} is not one: a record's members keep the order of its
     * components.
     */
    static Stream<String> jacksonProperties() {
        return Stream.of(
            "spring.jackson.property-naming-strategy=SNAKE_CASE",
            "spring.jackson.visibility.getter=none",
            "spring.jackson.default-property-inclusion=non_default",
            "spring.jackson.datatype.datetime.write-dates-as-timestamps=true",
            "spring.jackson.datatype.datetime.truncate-to-msecs-on-write=true",
            "spring.jackson.datatype.enum.write-enums-using-to-string=true",
            "spring.jackson.datatype.enum.write-enums-using-index=true",
            "spring.jackson.datatype.enum.write-enums-to-lowercase=true",
            "spring.jackson.serialization.write-single-elem-arrays-unwrapped=true",
            "spring.jackson.json.write.write-numbers-as-strings=true",
            "spring.jackson.json.write.escape-non-ascii=true",
            "spring.jackson.serialization.indent-output=true");
    }

    @ParameterizedTest
    @MethodSource("jacksonProperties")
    void aJacksonPropertyOfTheHostDoesNotChangeThePayloads(String property) {
        runner.withPropertyValues(property).run(context -> {
            assertNull(context.getStartupFailure());
            assertNotEquals(HOST_DEFAULT, context.getBean(ObjectMapper.class).writeValueAsString(PayloadVectors.CHARGE),
                property + " changes what the host's mapper writes");
            assertTheBusesWriteTheVector(context);
        });
    }

    @Test
    void aCustomizerOfTheHostsMapperDoesNotChangeThePayloads() {
        runner.withBean("hostsCustomizer", JsonMapperBuilderCustomizer.class, () -> builder -> builder
                .propertyNamingStrategy(PropertyNamingStrategies.KEBAB_CASE)
                .enable(EnumFeature.WRITE_ENUMS_USING_INDEX))
            .run(context -> {
                assertNull(context.getStartupFailure());
                assertNotEquals(HOST_DEFAULT,
                    context.getBean(ObjectMapper.class).writeValueAsString(PayloadVectors.CHARGE));
                assertTheBusesWriteTheVector(context);
            });
    }

    @Test
    void anotherMapperOfTheHostDoesNotChangeThePayloads() {
        // The host's own JsonMapper replaces Spring Boot's, which backs off.
        runner.withBean("hostsOwnMapper", JsonMapper.class,
                () -> JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.UPPER_CAMEL_CASE).build())
            .run(context -> {
                assertNull(context.getStartupFailure());
                assertNotEquals(HOST_DEFAULT,
                    context.getBean(ObjectMapper.class).writeValueAsString(PayloadVectors.CHARGE));
                assertTheBusesWriteTheVector(context);
            });
    }

    @Test
    void theBusesAndTheirAutoConfigurationTakeNoMapper() {
        assertEquals(List.of(), PayloadWiring.mappersTakenBy(OwnerOutboxEventBus.class, OwnerCommandBus.class,
            OwnerPersistenceUnits.class, JpaPersistenceAutoConfiguration.class));
    }

    private void assertTheBusesWriteTheVector(AssertableApplicationContext context) {
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.execute("CREATE TABLE " + OUTBOX + " ("
            + "message_id VARCHAR(64) PRIMARY KEY, event_id VARCHAR(64) NOT NULL, message_kind VARCHAR(20) NOT NULL,"
            + " message_type VARCHAR(128) NOT NULL, event_type VARCHAR(128) NOT NULL, schema_version VARCHAR(16) NOT NULL,"
            + " tenant_id BIGINT, partition_key VARCHAR(128) NOT NULL, payload VARCHAR(4000) NOT NULL,"
            + " reliability VARCHAR(20) NOT NULL, producer_plugin_id VARCHAR(128) NOT NULL,"
            + " scope VARCHAR(20) NOT NULL, correlation_id VARCHAR(128) NOT NULL, causation_id VARCHAR(128),"
            + " traceparent VARCHAR(128), tracestate VARCHAR(512), status VARCHAR(20) NOT NULL,"
            + " occurred_at TIMESTAMP WITH TIME ZONE NOT NULL, available_at TIMESTAMP WITH TIME ZONE NOT NULL,"
            + " attempt_count INTEGER NOT NULL, claim_owner VARCHAR(128), claim_until TIMESTAMP WITH TIME ZONE,"
            + " published_at TIMESTAMP WITH TIME ZONE, last_error_code VARCHAR(128),"
            + " created_at TIMESTAMP WITH TIME ZONE NOT NULL)");
        OwnerPersistenceProvider owners = context.getBean(OwnerPersistenceProvider.class);
        PersistenceCapability persistence = owners.forOwner(OWNER).orElseThrow();
        CommandSender commands = owners.commandBusFor(OWNER).orElseThrow();

        TenantScopes.within(TenantScope.tenant(Long.parseLong(TENANT)), () -> persistence.unitOfWork().required(() -> {
            owners.eventBusFor(OWNER).orElseThrow().publishIntegration(new ChargeRecordedEvent());
            owners.eventBusFor(OWNER).orElseThrow().publishIntegration(new ChargeNoticedEvent());
            return commands.send(new OutgoingCommand(CommandType.of("ReserveStock", "1.1.0", Object.class),
                PayloadVectors.CHARGE, "o-7", null, TENANT, null));
        }));

        Map<String, String> payloads = new java.util.HashMap<>();
        jdbc.queryForList("SELECT message_kind, payload FROM " + OUTBOX).forEach(row ->
            payloads.put(String.valueOf(row.get("message_kind")), String.valueOf(row.get("payload"))));
        assertEquals(PayloadVectors.CHARGE_JSON, payloads.get("EVENT"), "the event the outbox records");
        assertEquals("{\"payload\":" + PayloadVectors.CHARGE_JSON
            + ",\"idempotencyScope\":\"ReserveStock\",\"idempotencyKey\":\"o-7\"}", payloads.get("COMMAND"),
            "the command the outbox records");
        assertEquals(1, bestEffort.size());
        assertEquals(PayloadVectors.CHARGE_JSON, bestEffort.get(0).payload(), "the BEST_EFFORT event sent");
    }

    private static String hostWrites(ApplicationContextRunner runner) {
        AtomicReference<String> written = new AtomicReference<>();
        runner.run(context -> written.set(context.getBean(ObjectMapper.class).writeValueAsString(PayloadVectors.CHARGE)));
        return written.get();
    }
}
