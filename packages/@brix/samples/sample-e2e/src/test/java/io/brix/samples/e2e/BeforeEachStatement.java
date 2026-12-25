/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.e2e;

import java.util.Map;
import java.util.function.Consumer;

import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;

/**
 * Has the host do something each time Hibernate is about to send a statement, before it asks for the connection: what a
 * handler does on its way to the database. The host's tenant statement verifier sees the statement afterwards, as always.
 */
final class BeforeEachStatement implements BeanPostProcessor {

    private final Consumer<String> work;

    /**
     * Creates the bean.
     *
     * @param work what to do, given the statement
     */
    BeforeEachStatement(Consumer<String> work) {
        this.work = work;
    }

    @Override
    public Object postProcessBeforeInitialization(Object bean, String beanName) {
        if (bean instanceof LocalContainerEntityManagerFactoryBean persistenceUnit) {
            Map<String, Object> settings = persistenceUnit.getJpaPropertyMap();
            StatementInspector verifier = (StatementInspector) settings.get(AvailableSettings.STATEMENT_INSPECTOR);
            settings.put(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) sql -> {
                work.accept(sql);
                return verifier.inspect(sql);
            });
        }
        return bean;
    }
}
