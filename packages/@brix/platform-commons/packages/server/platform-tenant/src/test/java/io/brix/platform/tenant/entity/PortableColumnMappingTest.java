/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.tenant.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.boot.spi.MetadataImplementor;
import org.hibernate.mapping.Column;
import org.junit.jupiter.api.Test;

/**
 * The tenant entities' JSON documents and long texts write no column type of their own: the database's dialect gives
 * it (standard-link queue item 26, 26d, D208; RFC-016). Until 26d they wrote {@code columnDefinition = "JSONB"} and
 * {@code "TEXT"}, which Hibernate hands every database verbatim; now the JSON documents carry the JSON type code and
 * the long texts {@code length = Integer.MAX_VALUE}. On PostgreSQL that must still give the types V001 creates; a
 * mapping that gives {@code varchar(255)} instead is how {@code ddl-auto: update} once narrowed
 * {@code biz_tenant_audit_log.description}, which V002 had to restore.
 *
 * <p>No database: Hibernate builds the mapping for PostgreSQL 15 without connecting.</p>
 */
class PortableColumnMappingTest {

    private static final List<Class<?>> ENTITIES =
        List.of(Tenant.class, Organization.class, TenantAuditLog.class, BizUserProfile.class);

    @Test
    void postgreSqlGetsTheMigratedTypesFromTheDialect() {
        Map<String, String> expected = new TreeMap<>(Map.of(
            "Tenant.allowedLoginMethods", "jsonb",
            "Tenant.passwordPolicy", "jsonb",
            "Tenant.notificationChannels", "jsonb",
            "Tenant.businessHours", "jsonb",
            "Tenant.settings", "jsonb",
            "BizUserProfile.preferences", "jsonb",
            "BizUserProfile.extended", "jsonb",
            "TenantAuditLog.context", "jsonb",
            "TenantAuditLog.description", "text",
            "Organization.description", "text"));

        assertEquals(expected, postgreSqlTypes(expected));
    }

    /** The column type Hibernate derives on PostgreSQL 15 for each {@code Entity.property} named in the keys. */
    private static Map<String, String> postgreSqlTypes(Map<String, String> properties) {
        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
            .applySetting("hibernate.boot.allow_jdbc_metadata_access", "false")
            .applySetting("jakarta.persistence.database-product-name", "PostgreSQL")
            .applySetting("jakarta.persistence.database-major-version", "15")
            .build();
        try {
            MetadataSources sources = new MetadataSources(registry);
            ENTITIES.forEach(sources::addAnnotatedClass);
            MetadataImplementor metadata = (MetadataImplementor) sources.buildMetadata();
            Map<String, String> types = new TreeMap<>();
            for (Class<?> entity : ENTITIES) {
                metadata.getEntityBinding(entity.getName()).getProperties().forEach(property -> {
                    String name = entity.getSimpleName() + "." + property.getName();
                    if (properties.containsKey(name)) {
                        Column column = (Column) property.getValue().getSelectables().get(0);
                        types.put(name, column.getSqlType(metadata));
                    }
                });
            }
            return types;
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }
}
