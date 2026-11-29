/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.fixturepersistence.service;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** A platform plugin's service class that runs its own transactions: forbidden (root BRX-RS-DATA-025, DATA-028). */
public final class ManagesTransactions {

    /** Opens a Spring transaction. */
    @Transactional
    public void save() {
    }

    /**
     * Spring's transaction template.
     *
     * @return the type
     */
    public Class<TransactionTemplate> template() {
        return TransactionTemplate.class;
    }

    /** Opens a JTA transaction. */
    @jakarta.transaction.Transactional
    public void saveWithJta() {
    }
}
