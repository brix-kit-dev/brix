/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import java.util.function.Supplier;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.runtime.sdk.capability.UnitOfWork;

/** Unit of work for tests on a database: a transaction of its own, as the persistence adapter opens one for an owner. */
final class TransactionTemplateUnitOfWork implements UnitOfWork {

    private final TransactionTemplate readWrite;
    private final TransactionTemplate readOnly;

    TransactionTemplateUnitOfWork(PlatformTransactionManager transactions, int limitSeconds) {
        this.readWrite = new TransactionTemplate(transactions);
        this.readWrite.setTimeout(limitSeconds);
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setTimeout(limitSeconds);
        this.readOnly.setReadOnly(true);
    }

    @Override
    public <T> T required(Supplier<T> work) {
        return readWrite.execute(status -> work.get());
    }

    @Override
    public <T> T readOnly(Supplier<T> work) {
        return readOnly.execute(status -> work.get());
    }
}
