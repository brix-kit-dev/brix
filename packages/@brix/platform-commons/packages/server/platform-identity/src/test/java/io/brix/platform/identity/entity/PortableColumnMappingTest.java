/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.boot.spi.MetadataImplementor;
import org.hibernate.mapping.Column;
import org.junit.jupiter.api.Test;

/**
 * The long texts here, a platform administrator's notes and a passkey's attestation object, write no column type of
 * their own: the database's dialect gives it (standard-link queue item 26, 26d, D208; RFC-016). Hibernate would hand a
 * {@code columnDefinition = "TEXT"} to every database verbatim, so they carry {@code length = Integer.MAX_VALUE}. On
 * PostgreSQL that must still give the {@code text} that V001 and V009 create.
 *
 * <p>No database: Hibernate builds the mapping for PostgreSQL 15 without connecting.</p>
 */
class PortableColumnMappingTest {

    @Test
    void postgreSqlGetsTheMigratedTypeFromTheDialect() {
        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
            .applySetting("hibernate.boot.allow_jdbc_metadata_access", "false")
            .applySetting("jakarta.persistence.database-product-name", "PostgreSQL")
            .applySetting("jakarta.persistence.database-major-version", "15")
            .build();
        try {
            MetadataImplementor metadata = (MetadataImplementor) new MetadataSources(registry)
                .addAnnotatedClass(PlatformAdmin.class)
                .addAnnotatedClass(PlatformPasskey.class)
                .buildMetadata();

            assertEquals("text", sqlType(metadata, PlatformAdmin.class, "notes"));
            assertEquals("text", sqlType(metadata, PlatformPasskey.class, "attestationObject"));
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }

    private static String sqlType(MetadataImplementor metadata, Class<?> entity, String property) {
        Column column = (Column) metadata.getEntityBinding(entity.getName())
            .getProperty(property).getValue().getSelectables().get(0);
        return column.getSqlType(metadata);
    }
}
