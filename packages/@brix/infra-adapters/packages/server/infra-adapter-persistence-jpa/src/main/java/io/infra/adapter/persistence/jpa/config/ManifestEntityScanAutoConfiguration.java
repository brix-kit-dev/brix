/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa.config;

import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.util.ClassUtils;

import jakarta.persistence.EntityManagerFactory;

/**
 * Names the types the shared persistence unit maps before it is built: those of the Owners whose manifests declare
 * PersistenceCapability, and no others (root BRX-RS-DATA-027; Kafka design §14 K18). Spring Boot then scans no package
 * for entities, so neither an {@code @EntityScan} nor the package of the Host's application class adds one.
 *
 * @author Brix Platform Authors
 * @since 3.3.0
 */
@AutoConfiguration(before = HibernateJpaAutoConfiguration.class)
@ConditionalOnClass(EntityManagerFactory.class)
@ConditionalOnProperty(prefix = "brix.persistence", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ManifestEntityScanAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ManifestEntityScanAutoConfiguration.class);

    /**
     * The mapped types of every Owner whose manifest declares PersistenceCapability, in place of Spring Boot's own bean
     * of this name.
     *
     * @return the types of the shared persistence unit
     */
    @Bean
    public PersistenceManagedTypes persistenceManagedTypes() {
        Set<String> types = ManifestEntities.of(ClassUtils.getDefaultClassLoader());
        log.info("event=persistence.managed_types types={}", types);
        return PersistenceManagedTypes.of(List.copyOf(types), List.of());
    }
}
